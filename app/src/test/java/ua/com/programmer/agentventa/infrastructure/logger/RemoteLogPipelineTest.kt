package ua.com.programmer.agentventa.infrastructure.logger

import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import ua.com.programmer.agentventa.data.local.entity.DebugLogEntry
import ua.com.programmer.agentventa.data.local.entity.UserAccount
import ua.com.programmer.agentventa.data.remote.TokenManager
import ua.com.programmer.agentventa.data.remote.TokenManagerImpl
import ua.com.programmer.agentventa.data.remote.api.DebugLogApi
import ua.com.programmer.agentventa.data.remote.api.HttpClientApi
import ua.com.programmer.agentventa.data.remote.api.RelayApi
import ua.com.programmer.agentventa.data.remote.dto.DebugLogUploadDto
import ua.com.programmer.agentventa.data.remote.dto.RelayAckData
import ua.com.programmer.agentventa.data.remote.dto.RelayEnvelope
import ua.com.programmer.agentventa.data.remote.dto.RelayPullData
import ua.com.programmer.agentventa.data.remote.dto.RelayPullMessage
import ua.com.programmer.agentventa.data.repository.RelaySyncClient
import ua.com.programmer.agentventa.domain.repository.DebugLogRepository
import ua.com.programmer.agentventa.domain.repository.LogRepository
import ua.com.programmer.agentventa.fake.FakeUserAccountRepository
import ua.com.programmer.agentventa.infrastructure.config.ApiKeyProvider
import ua.com.programmer.agentventa.utility.Constants
import java.io.Closeable
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Remote activation of debug logs, from the server option to the bytes on the
 * wire. Each mode's option path runs through its real code (TokenManagerImpl for
 * direct 1C, RelaySyncClient for relay) and the upload goes through real
 * Retrofit/Gson to a local HTTP server, checked against what sphynx's
 * handlers/device/logs.go accepts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class RemoteLogPipelineTest {

    private data class Received(val path: String, val auth: String, val body: JsonObject)

    private val received = CopyOnWriteArrayList<Received>()
    @Volatile private var responseCode = 204

    private lateinit var server: FakeRelayServer
    private lateinit var api: DebugLogApi
    private lateinit var prefs: SharedPreferences

    private val accounts = FakeUserAccountRepository()
    private val queue = InMemoryDebugLogRepository()
    private val tickle = RemoteLogTickle()
    private val localLog = RecordingLogRepository()
    private val logger: Logger = mock()
    private val keys: ApiKeyProvider = mock {
        on { webSocketApiKey } doReturn "test-key"
        on { hasBackendHost() } doReturn true
        on { hasWebSocketApiKey() } doReturn true
    }

    @Before
    fun setUp() {
        server = FakeRelayServer()
        api = Retrofit.Builder()
            .baseUrl("http://127.0.0.1:${server.port}/")
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(DebugLogApi::class.java)
        prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("remote_log_test", 0)
        prefs.edit().clear().commit()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun account(dataFormat: String, options: String = "{}") = UserAccount(
        guid = DEVICE,
        isCurrent = 1,
        description = "Agent 7",
        dataFormat = dataFormat,
        options = options,
    )

    private fun uploader(toggle: DebugLogToggle, logApi: DebugLogApi = api) = RemoteLogUploader(
        queue, toggle, tickle, logApi, accounts, keys, localLog,
    )

    private fun sink(toggle: DebugLogToggle) =
        RemoteLogSink(queue, toggle, tickle, Dispatchers.IO)

    private suspend fun DebugLogToggle.awaitState(expected: Boolean) = withTimeout(WAIT_MS) {
        while (isEnabled() != expected) delay(10)
    }

    private suspend fun awaitPending(count: Int) = withTimeout(WAIT_MS) {
        while (queue.pendingCount() < count) delay(10)
    }

    private fun assertUploadedOne(message: String) {
        assertThat(received).hasSize(1)
        val request = received.single()
        assertThat(request.path).isEqualTo("/api/v1/device/logs")
        assertThat(request.auth).isEqualTo("Bearer test-key:$DEVICE")
        // sphynx decodes with DisallowUnknownFields: any other key is a 400.
        assertThat(request.body.keySet()).containsExactly(
            "device_uuid", "account_description", "app_version", "app_version_code", "entries",
        )
        assertThat(request.body.get("device_uuid").asString).isEqualTo(DEVICE)
        val entries = request.body.getAsJsonArray("entries")
        assertThat(entries.size()).isEqualTo(1)
        val entry = entries[0].asJsonObject
        assertThat(entry.keySet()).containsAtLeast("timestamp", "level", "tag", "message")
        assertThat(entry.keySet() - setOf("timestamp", "level", "tag", "message", "fields")).isEmpty()
        assertThat(entry.get("tag").asString).isEqualTo("AV-Test")
        assertThat(entry.get("message").asString).isEqualTo(message)
        assertThat(entry.getAsJsonObject("fields").get("receipt").asString).isEqualTo("r-1")
    }

    @Test
    fun `direct 1C - option from GET check enables upload`() = runBlocking {
        accounts.addAccounts(account(Constants.SYNC_FORMAT_HTTP))
        val toggle = DebugLogToggle(prefs, accounts)
        toggle.awaitInitialized()
        assertThat(toggle.isEnabled()).isFalse()

        // What Gson hands to TokenManagerImpl from GET check/{id}.
        val http: HttpClientApi = mock()
        whenever(http.check(any())).thenReturn(
            mapOf("token" to "t-1", "read" to true, "license" to "L-1", "debugLogsEnabled" to true)
        )
        val tokens = TokenManagerImpl(accounts, logger)
        tokens.configure(accounts.getCurrent())
        tokens.setApiService(http)
        assertThat(tokens.refreshToken("test")).isInstanceOf(TokenManager.TokenResult.Success::class.java)
        toggle.awaitState(true)

        sink(toggle).emit("D", "AV-Test", "direct", mapOf("receipt" to "r-1"))
        awaitPending(1)
        uploader(toggle).flushNow()

        assertUploadedOne("direct")
        assertThat(queue.pendingCount()).isEqualTo(0)
    }

    @Test
    fun `relay - option from pull enables and later disables upload`() = runBlocking {
        accounts.addAccounts(account(Constants.SYNC_FORMAT_RELAY_REST))
        val toggle = DebugLogToggle(prefs, accounts)
        toggle.awaitInitialized()
        assertThat(toggle.isEnabled()).isFalse()

        val relay = relayClientDelivering(debugLogsEnabled = true)
        relay.pullCatalog(accounts.getCurrent()!!).toList()
        toggle.awaitState(true)

        sink(toggle).emit("D", "AV-Test", "relay", mapOf("receipt" to "r-1"))
        awaitPending(1)
        uploader(toggle).flushNow()
        assertUploadedOne("relay")

        relayClientDelivering(debugLogsEnabled = false)
            .pullCatalog(accounts.getCurrent()!!).toList()
        toggle.awaitState(false)

        sink(toggle).emit("D", "AV-Test", "after off", null)
        delay(100)
        assertThat(queue.pendingCount()).isEqualTo(0)
    }

    private suspend fun relayClientDelivering(debugLogsEnabled: Boolean): RelaySyncClient {
        val options = JsonObject().apply {
            addProperty("value_id", Constants.VALUE_ID_OPTIONS)
            addProperty("read", true)
            addProperty("debugLogsEnabled", debugLogsEnabled)
        }
        val message = RelayPullMessage(messageId = "m-1", items = listOf(options))
        val relayApi: RelayApi = mock()
        whenever(relayApi.pull(any(), any())).thenReturn(
            RelayEnvelope(RelayPullData(count = 1, messages = listOf(message)), success = true),
            RelayEnvelope(RelayPullData(count = 0), success = true),
        )
        whenever(relayApi.ack(any(), any())).thenReturn(RelayEnvelope<RelayAckData>(success = true))
        return RelaySyncClient(relayApi, mock(), accounts, keys, prefs, logger)
    }

    @Test
    fun `cold process - flush waits for the option before deciding`() = runBlocking {
        accounts.addAccounts(
            account(Constants.SYNC_FORMAT_RELAY_REST, """{"debugLogsEnabled":true}""")
        )
        queue.record("D", "AV-Test", "before kill", """{"receipt":"r-1"}""")

        // No wait between construction and flush, as in a worker-started process.
        uploader(DebugLogToggle(prefs, accounts)).flushNow()

        assertUploadedOne("before kill")
    }

    @Test
    fun `option off - nothing is recorded or sent`() = runBlocking {
        accounts.addAccounts(account(Constants.SYNC_FORMAT_HTTP))
        val toggle = DebugLogToggle(prefs, accounts)
        toggle.awaitInitialized()

        sink(toggle).emit("D", "AV-Test", "ignored", null)
        delay(100)
        uploader(toggle).flushNow()

        assertThat(queue.pendingCount()).isEqualTo(0)
        assertThat(received).isEmpty()
    }

    private suspend fun enabledToggle(): DebugLogToggle {
        accounts.addAccounts(
            account(Constants.SYNC_FORMAT_RELAY_REST, """{"debugLogsEnabled":true}""")
        )
        return DebugLogToggle(prefs, accounts).also { it.awaitState(true) }
    }

    @Test
    fun `rows trimmed by the size budget stay queued and ship next`() = runBlocking {
        val toggle = enabledToggle()
        val large = "x".repeat(Constants.DEBUG_LOG_BATCH_BYTES / 2)
        repeat(3) { queue.record("D", "AV-Test", "$it-$large", "{}") }

        uploader(toggle).flushNow()

        assertThat(queue.pendingCount()).isEqualTo(0)
        val shipped = received.flatMap { request ->
            request.body.getAsJsonArray("entries").map {
                it.asJsonObject.get("message").asString.substringBefore('-')
            }
        }
        assertThat(received.size).isGreaterThan(1)
        assertThat(shipped).containsExactly("0", "1", "2").inOrder()
    }

    @Test
    fun `server error keeps rows and is noted once in the local log`() = runBlocking {
        val toggle = enabledToggle()
        queue.record("D", "AV-Test", "kept", "{}")
        responseCode = 500

        uploader(toggle).flushNow()

        assertThat(queue.pendingCount()).isEqualTo(1)
        assertThat(queue.attempts).isEqualTo(1)
        assertThat(localLog.lines.single()).contains("HTTP 500")
    }

    @Test
    fun `auth rejection keeps rows`() = runBlocking {
        val toggle = enabledToggle()
        queue.record("D", "AV-Test", "kept", "{}")
        responseCode = 401

        uploader(toggle).flushNow()

        assertThat(queue.pendingCount()).isEqualTo(1)
    }

    @Test
    fun `malformed batch rejection drops rows so the queue cannot jam`() = runBlocking {
        val toggle = enabledToggle()
        queue.record("D", "AV-Test", "poison", "{}")
        responseCode = 400

        uploader(toggle).flushNow()

        assertThat(queue.pendingCount()).isEqualTo(0)
        assertThat(received).hasSize(1)
        assertThat(localLog.lines.single()).contains("HTTP 400")
    }

    @Test
    fun `no network keeps rows and flush returns instead of looping`() = runBlocking {
        val toggle = enabledToggle()
        queue.record("D", "AV-Test", "kept", "{}")
        server.close()

        withTimeout(WAIT_MS) { uploader(toggle).flushNow() }

        assertThat(queue.pendingCount()).isEqualTo(1)
        assertThat(localLog.lines.single()).contains("Upload failed")
    }

    @Test
    fun `log line during an upload does not cancel it`() = runBlocking {
        val toggle = enabledToggle()
        val requestStarted = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val slowApi = object : DebugLogApi {
            override suspend fun uploadLogs(auth: String, body: DebugLogUploadDto): Response<Unit> {
                calls.incrementAndGet()
                requestStarted.complete(Unit)
                release.await()
                return Response.success(Unit)
            }
        }
        queue.record("D", "AV-Test", "in flight", "{}")
        uploader(toggle, slowApi).start()
        withTimeout(WAIT_MS) { requestStarted.await() }

        // Longer than the debounce: the old collectLatest loop would have cancelled
        // the request here and sent the same rows again.
        tickle.signal()
        delay(Constants.DEBUG_LOG_DEBOUNCE_MS + 500)
        release.complete(Unit)

        withTimeout(WAIT_MS) { while (queue.pendingCount() > 0) delay(10) }
        assertThat(calls.get()).isEqualTo(1)
    }

    @Test
    fun `steady log traffic does not starve the upload`() = runBlocking {
        val toggle = enabledToggle()
        uploader(toggle).start()
        val writer = sink(toggle)

        // Faster than the debounce, for longer than the debounce.
        withTimeout(WAIT_MS) {
            var n = 0
            while (received.isEmpty()) {
                writer.emit("D", "AV-Test", "line ${n++}", null)
                delay(Constants.DEBUG_LOG_DEBOUNCE_MS / 10)
            }
        }
        assertThat(received).isNotEmpty()
    }

    /** Minimal HTTP/1.1 endpoint: records each request and answers with [responseCode]. */
    private inner class FakeRelayServer : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = socket.localPort

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    try {
                        socket.accept().use { client ->
                            val input = DataInputStream(client.getInputStream())
                            val request = generateSequence { readHeaderLine(input) }
                                .takeWhile { it.isNotEmpty() }
                                .toList()
                            val headers = request.drop(1).associate {
                                it.substringBefore(':').lowercase() to it.substringAfter(':').trim()
                            }
                            val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
                            input.readFully(body)
                            received.add(
                                Received(
                                    path = request.first().split(' ')[1],
                                    auth = headers["authorization"].orEmpty(),
                                    body = JsonParser.parseString(body.toString(Charsets.UTF_8)).asJsonObject,
                                )
                            )
                            client.getOutputStream().write(
                                "HTTP/1.1 $responseCode X\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                    .toByteArray()
                            )
                        }
                    } catch (_: java.io.IOException) {
                        // Closed by close() or the client went away.
                    }
                }
            }
        }

        private fun readHeaderLine(input: DataInputStream): String {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) return line.toString().trimEnd('\r')
                line.append(c.toChar())
            }
        }

        override fun close() = socket.close()
    }

    private class InMemoryDebugLogRepository : DebugLogRepository {
        private val rows = mutableListOf<DebugLogEntry>()
        private var nextId = 1L
        var attempts = 0
            private set

        override suspend fun record(level: String, tag: String, message: String, fieldsJson: String) {
            synchronized(rows) {
                rows.add(
                    DebugLogEntry(
                        id = nextId++,
                        timestamp = 1_700_000_000_000L,
                        level = level,
                        tag = tag,
                        message = message,
                        fields = fieldsJson,
                    )
                )
            }
        }

        override suspend fun pending(limit: Int) =
            synchronized(rows) { rows.filter { it.sent == 0 }.take(limit) }

        override suspend fun markSent(ids: List<Long>) {
            synchronized(rows) {
                rows.replaceAll { if (it.id in ids) it.copy(sent = 1) else it }
            }
        }

        override suspend fun bumpAttempts(ids: List<Long>) {
            synchronized(rows) { attempts++ }
        }

        override suspend fun pendingCount() = synchronized(rows) { rows.count { it.sent == 0 } }

        override suspend fun totalCount() = synchronized(rows) { rows.size }

        override suspend fun clearSent(): Int = synchronized(rows) {
            val before = rows.size
            rows.removeAll { it.sent != 0 }
            before - rows.size
        }
    }

    private class RecordingLogRepository : LogRepository {
        val lines = CopyOnWriteArrayList<String>()
        override suspend fun log(level: String, tag: String, message: String) {
            lines.add(message)
        }
        override fun fetchLogs() = throw UnsupportedOperationException()
        override suspend fun readLogs() = throw UnsupportedOperationException()
        override suspend fun cleanUp() = 0
    }

    private companion object {
        const val DEVICE = "device-guid-1"
        const val WAIT_MS = 10_000L
    }
}
