package ua.com.programmer.agentventa.infrastructure.logger

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ua.com.programmer.agentventa.BuildConfig
import ua.com.programmer.agentventa.data.local.entity.DebugLogEntry
import ua.com.programmer.agentventa.data.remote.api.DebugLogApi
import ua.com.programmer.agentventa.data.remote.dto.DebugLogEntryDto
import ua.com.programmer.agentventa.data.remote.dto.DebugLogUploadDto
import ua.com.programmer.agentventa.domain.repository.DebugLogRepository
import ua.com.programmer.agentventa.domain.repository.LogRepository
import ua.com.programmer.agentventa.domain.repository.UserAccountRepository
import ua.com.programmer.agentventa.infrastructure.config.ApiKeyProvider
import ua.com.programmer.agentventa.utility.Constants
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Drains [DebugLogRepository] into the relay server's `/api/v1/device/logs`
 * endpoint over plain HTTP. The same path serves direct-1C and relay accounts:
 * only the way [DebugLogToggle] learns the option differs between them.
 *
 * Lifecycle:
 *   - [start] is called from [ua.com.programmer.agentventa.presentation.main.AgentApplication.onCreate].
 *     It is idempotent.
 *   - The drain loop wakes on two signals (merged and conflated): the
 *     [RemoteLogTickle] from [RemoteLogSink] and a [DebugLogToggle] flip from
 *     off→on. It handles one signal at a time, so a log line written during an
 *     upload never cancels that upload; it only schedules one more pass.
 *   - [flushNow] is a single pass for the periodic [RemoteLogFlushWorker].
 *   - When the toggle is off, no work happens; pending rows stay in the table
 *     until the toggle is flipped on (or until the ring-buffer cap evicts them).
 *
 * Backoff:
 *   - Transient failure, 401, 403, 404, 408, 429: keep the rows and retry after
 *     5s → 10s → 30s → 60s → 5min cap, until success.
 *   - Other 4xx: drop the batch (mark as sent) — avoids a permanent jam on a
 *     bad row.
 */
@Singleton
class RemoteLogUploader @Inject constructor(
    private val repository: DebugLogRepository,
    private val toggle: DebugLogToggle,
    private val tickle: RemoteLogTickle,
    private val api: DebugLogApi,
    private val userAccountRepository: UserAccountRepository,
    private val apiKeyProvider: ApiKeyProvider,
    private val logRepository: LogRepository,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val drainMutex = Mutex()
    private var loopJob: Job? = null

    @Volatile private var backoffMs: Long = 0L

    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            merge(
                tickle.asFlow(),
                toggle.enabled.filter { it }.map { },
            ).conflate().collect {
                // The delay groups a burst of log lines into one POST.
                delay(Constants.DEBUG_LOG_DEBOUNCE_MS)
                try {
                    drainWithBackoff()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Diagnostics must not take the app down. Rows stay in the
                    // table and the next signal tries again.
                }
            }
        }
    }

    /**
     * One upload pass that gives up on the first transient failure; the worker's
     * next periodic run is the retry. Waits for the toggle's first read because
     * this usually runs right after a cold process start.
     */
    suspend fun flushNow() {
        toggle.awaitInitialized()
        drainOnce()
    }

    private suspend fun drainWithBackoff() {
        while (!drainOnce()) {
            backoffMs = nextBackoff(backoffMs)
            delay(backoffMs)
        }
    }

    /**
     * Uploads batches until the queue is empty or the toggle turns off.
     *
     * @return false if a transient failure stopped the pass. The mutex is
     * released at that point, so a backoff delay never blocks [flushNow].
     */
    private suspend fun drainOnce(): Boolean {
        drainMutex.withLock {
            if (!apiKeyProvider.hasBackendHost() || !apiKeyProvider.hasWebSocketApiKey()) return true

            while (toggle.isEnabled()) {
                val batch = repository.pending(Constants.DEBUG_LOG_BATCH_LIMIT)
                if (batch.isEmpty()) return true

                // No identity → cannot authenticate. Stop trying until next signal.
                val account = userAccountRepository.getCurrent()
                if (account == null || account.guid.isBlank()) return true

                val payload = buildPayload(batch, account.guid, account.description)
                // The payload is a prefix of the batch; rows trimmed by the size
                // budget are not touched and ship in the next pass.
                val ids = batch.take(payload.entries.size).map { it.id }

                when (val outcome = upload(account.guid, payload)) {
                    Outcome.Success -> {
                        repository.markSent(ids)
                        repository.clearSent() // keep DB tidy; rows are now redundant
                        if (backoffMs > 0L) note("D", "Upload resumed")
                        backoffMs = 0L
                    }
                    is Outcome.DropBatch -> {
                        // Poison: mark as sent so we don't loop on the same broken
                        // payload forever.
                        repository.markSent(ids)
                        repository.clearSent()
                        note("W", "Dropped ${ids.size} entries: HTTP ${outcome.code}")
                        backoffMs = 0L
                    }
                    is Outcome.RetryLater -> {
                        repository.bumpAttempts(ids)
                        if (backoffMs == 0L) note("W", "Upload failed: ${outcome.reason}")
                        return false
                    }
                }
            }
        }
        return true
    }

    private suspend fun upload(deviceUuid: String, payload: DebugLogUploadDto): Outcome {
        val authHeader = "Bearer ${apiKeyProvider.webSocketApiKey}:$deviceUuid"
        return try {
            val response = api.uploadLogs(authHeader, payload)
            when {
                response.isSuccessful -> Outcome.Success
                response.code() in KEEP_ROWS_CODES -> Outcome.RetryLater("HTTP ${response.code()}")
                response.code() in 400..499 -> Outcome.DropBatch(response.code())
                else -> Outcome.RetryLater("HTTP ${response.code()}")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Outcome.RetryLater(e.toString())
        }
    }

    // Goes to the user-visible log only. Logger would feed the line back into
    // the remote sink, and a failing upload would then generate its own traffic.
    private suspend fun note(level: String, message: String) {
        logRepository.log(level, LOG_TAG, message)
    }

    private fun buildPayload(
        batch: List<DebugLogEntry>,
        deviceUuid: String,
        accountDescription: String,
    ): DebugLogUploadDto {
        // Bound serialized size at DEBUG_LOG_BATCH_BYTES by trimming trailing
        // entries — naive char-count, conservatively under-estimates. Anything
        // dropped here remains in the DB and ships in the next batch.
        val budget = Constants.DEBUG_LOG_BATCH_BYTES
        val accepted = ArrayList<DebugLogEntryDto>(batch.size)
        var size = 256 // header overhead estimate
        for (e in batch) {
            val dto = DebugLogEntryDto(
                timestamp = e.timestamp,
                level = e.level,
                tag = e.tag,
                message = e.message,
                fields = parseFields(e.fields),
            )
            val rough = e.tag.length + e.message.length + e.fields.length + 64
            if (size + rough > budget && accepted.isNotEmpty()) break
            accepted.add(dto)
            size += rough
        }
        return DebugLogUploadDto(
            device_uuid = deviceUuid,
            account_description = accountDescription,
            app_version = BuildConfig.VERSION_NAME,
            app_version_code = BuildConfig.VERSION_CODE,
            entries = accepted,
        )
    }

    private fun parseFields(json: String): JsonObject? {
        if (json.isBlank() || json == "{}") return null
        return try {
            JsonParser.parseString(json).asJsonObject
        } catch (_: Throwable) {
            null
        }
    }

    private fun nextBackoff(prev: Long): Long = when {
        prev <= 0L -> 5_000L
        prev < 10_000L -> 10_000L
        prev < 30_000L -> 30_000L
        prev < 60_000L -> 60_000L
        else -> 300_000L
    }

    private sealed interface Outcome {
        data object Success : Outcome
        data class RetryLater(val reason: String) : Outcome
        data class DropBatch(val code: Int) : Outcome
    }

    private companion object {
        const val LOG_TAG = "AV-RemoteLog"

        // Says nothing about the rows themselves: a rotated API key or a server
        // rollout must not cost us the logs we were asked to collect. The
        // ring-buffer cap in DebugLogRepositoryImpl bounds what we keep.
        val KEEP_ROWS_CODES = setOf(401, 403, 404, 408, 429)
    }
}
