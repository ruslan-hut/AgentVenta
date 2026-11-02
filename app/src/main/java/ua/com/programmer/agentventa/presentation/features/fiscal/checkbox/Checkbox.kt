package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalOptions
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalService
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalState
import ua.com.programmer.agentventa.presentation.features.fiscal.OperationResult
import ua.com.programmer.agentventa.domain.repository.OrderRepository
import ua.com.programmer.agentventa.utility.Constants
import ua.com.programmer.agentventa.utility.XMap
import java.io.File
import java.io.IOException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Server time such as 2026-11-02T15:52:52.811674+00:00, shown in the device's time zone.
 * SimpleDateFormat because java.time needs API 26 and this app has no desugaring. It cannot
 * read microseconds, so the fraction goes first.
 */
internal fun toLocalDateTime(date: String, zone: TimeZone = TimeZone.getDefault()): String {
    if (date.length < 19) return ""
    return try {
        val parser = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        val moment = parser.parse(date.replace(Regex("\\.\\d+"), ""))
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }.format(moment!!)
    } catch (_: Exception) {
        date.replace("T", " ").substring(0, 19)
    }
}

/**
 * Checkbox PRRO client. The rule behind the error handling: only an explicit answer
 * from the server changes local state. A timeout or a dropped connection says nothing
 * about what happened on the server, so it never clears the session or the shift, and
 * never lets a receipt be treated as not created.
 *
 * Offline here means only that Checkbox has lost the tax service: it issues receipts from
 * its reserve numbers and sends them on later, and all this client does is report it. The
 * device itself must reach Checkbox; go-offline and sell-offline are deliberately unused.
 */
class Checkbox(
    private val orderRepository: OrderRepository,
    private val preferences: SharedPreferences,
    private val dns: Dns = Dns.SYSTEM,
    private val baseUrl: String = "https://api.checkbox.in.ua/",
    private val pollIntervalMs: Long = 1_000L,
    private val pollTimeoutMs: Long = 90_000L,
    private val logNetworkError: (String) -> Unit = {},
    private val reportRejectedReceipt: (receipt: String, message: String) -> Unit = { receipt, message ->
        val crashlytics = FirebaseCrashlytics.getInstance()
        crashlytics.log("Receipt: $receipt")
        crashlytics.recordException(Exception("Checkbox createReceipt failed; $message"))
    },
): FiscalService {

    override val serviceId = Constants.FISCAL_PROVIDER_CHECKBOX

    private var retrofit: Retrofit? = null
    private var api: CheckboxApi? = null
    private var options: FiscalOptions? = null

    @Volatile private var token: String = ""
    private var license: String = ""
    private var offlineMode: Boolean = false
    private var shiftId: String = ""
    private var shiftOpenedAt: String = ""

    private sealed interface ApiResult {
        data class Ok(val data: XMap) : ApiResult
        sealed interface Failure : ApiResult { val message: String }
        data class HttpError(val code: Int, override val message: String) : Failure
        data class NetworkError(override val message: String) : Failure
    }

    private sealed interface ReceiptStatus {
        data class Done(val createdOffline: Boolean) : ReceiptStatus
        data class Failed(val status: String, val reason: String) : ReceiptStatus
        data object Processing : ReceiptStatus
        data object NotFound : ReceiptStatus
        data class Unknown(val message: String) : ReceiptStatus
    }

    private fun build(): CheckboxApi {
        if (api != null) return api as CheckboxApi

        val okBuilder = OkHttpClient.Builder()
            .dns(dns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .addInterceptor {chain ->

                val builder = chain.request().newBuilder()
                builder
                    .addHeader("X-Client-Name", "ua.com.programmer.agentventa")
                    .addHeader("X-Client-Version", "v0.1")
                    .addHeader("X-Device-ID", "${options?.deviceId}")
                if (license.isNotBlank()) {
                    builder.addHeader("X-License-Key", license)
                }
                if (token.isNotBlank()) {
                    builder.addHeader("Authorization", "Bearer $token")
                }
                val request = builder.build()
                chain.proceed(request)
            }

//        if (BuildConfig.DEBUG) {
//            val logInterceptor = HttpLoggingInterceptor()
//            logInterceptor.level = HttpLoggingInterceptor.Level.BODY
//            okBuilder.addInterceptor(logInterceptor)
//        }
        val okHttp = okBuilder.build()

        retrofit = Retrofit.Builder()
            .addConverterFactory(GsonConverterFactory.create())
            .baseUrl(baseUrl)
            .client(okHttp)
            .build()

        api = retrofit?.create(CheckboxApi::class.java) as CheckboxApi

        return api as CheckboxApi
    }

    override fun currentState(): FiscalState {
        return FiscalState(
            authorized = token.isNotBlank(),
            offline = offlineMode,
            shiftOpened = shiftId.isNotBlank(),
            shiftOpenedAt = shiftOpenedAt,
        )
    }

    override suspend fun init(fiscalOptions: FiscalOptions): OperationResult {
        this.options = fiscalOptions
        if (license != fiscalOptions.fiscalNumber) {
            license = fiscalOptions.fiscalNumber
            clearSession()
            api = null
        }
        return OperationResult(true)
    }

    private fun clearSession() {
        token = ""
        shiftId = ""
        shiftOpenedAt = ""
    }

    override suspend fun cashierLogin(fiscalOptions: FiscalOptions): OperationResult {
        val response = callApi {
            build().cashierLogin(CashierPin(fiscalOptions.cashier))
        }
        if (response !is ApiResult.Ok) return failure(response)

        val newToken = response.data.text("access_token")
        if (newToken.isBlank()) return OperationResult(false, "Сервер не повернув токен касира")
        token = newToken

        val status = checkStatus(fiscalOptions)
        if (!status.success) {
            return OperationResult(false, "Касира авторизовано, але не вдалося отримати статус каси. ${status.message}")
        }
        return OperationResult(true)
    }

    override suspend fun cashierLogout(fiscalOptions: FiscalOptions): OperationResult {
        val response = callApi {
            build().cashierLogout()
        }
        if (response is ApiResult.Ok || (response as? ApiResult.HttpError)?.code == 401) {
            clearSession()
            return OperationResult(true)
        }
        return failure(response)
    }

    override suspend fun checkStatus(fiscalOptions: FiscalOptions): OperationResult {
        val response = callApi {
            build().checkStatus()
        }
        if (response !is ApiResult.Ok) return failure(response)

        offlineMode = response.data.getBoolean("offline_mode")
        // The shift comes from the cashier, not from this response: on a live test register
        // has_shift came back both true and false while a shift was open.
        if (token.isBlank()) return OperationResult(true)
        return getShift()
    }

    private fun applyShift(shift: XMap) {
        shiftId = if (shift.text("status") == SHIFT_OPENED) shift.text("id") else ""
        shiftOpenedAt = toLocalDateTime(shift.text("opened_at"))
    }

    // Polls until the shift leaves its in-progress statuses. A failed poll is not an
    // answer, so it just waits for the next one. Null means the time ran out.
    private suspend fun awaitShift(id: String): XMap? {
        var settled: XMap? = null
        withTimeoutOrNull(pollTimeoutMs) {
            while (settled == null) {
                delay(pollIntervalMs)
                val response = callApi { build().getShift(id) }
                if (response is ApiResult.Ok) {
                    val status = response.data.text("status")
                    if (status.isNotBlank() && status !in SHIFT_IN_PROGRESS) settled = response.data
                }
            }
        }
        return settled
    }

    override suspend fun openShift(fiscalOptions: FiscalOptions): OperationResult {
        if (shiftId.isNotBlank()) return OperationResult(false, "Зміна вже відкрита")
        val newShiftId = UUID.randomUUID().toString()
        val response = callApi {
            build().createShift(Shift(newShiftId))
        }
        if (response is ApiResult.NetworkError) {
            return OperationResult(false, "${response.message}. Зміна могла відкритися: перевірте статус каси")
        }
        if (response is ApiResult.HttpError) return failure(response)

        val shift = awaitShift(newShiftId)
            ?: return OperationResult(false, "Зміна ще не відкрилася. Перевірте статус каси пізніше")
        applyShift(shift)
        if (shiftId.isBlank()) {
            val reason = transactionError(shift, "initial_transaction")
            return OperationResult(false, "Не вдалося відкрити зміну. ${shift.text("status")} $reason".trim())
        }
        return OperationResult(true)
    }

    override suspend fun closeShift(fiscalOptions: FiscalOptions): OperationResult {
        val currentShiftId = shiftId
        if (currentShiftId.isBlank()) return OperationResult(false, "Немає відкритої зміни")

        val response = callApi {
            build().closeShift()
        }
        val closing = when (response) {
            is ApiResult.Ok -> response.data
            is ApiResult.Failure -> {
                // An earlier attempt may have closed it already, and the request itself
                // may have gone through with its response lost.
                val current = callApi { build().getShift(currentShiftId) }
                if (current !is ApiResult.Ok) return failure(response)
                val status = current.data.text("status")
                if (status != SHIFT_CLOSED && status != SHIFT_CLOSING) return failure(response)
                current.data
            }
        }

        val closed = if (closing.text("status") == SHIFT_CLOSED) closing else awaitShift(currentShiftId)
            ?: return OperationResult(false, "Зміна ще закривається. Перевірте статус каси пізніше")

        val status = closed.text("status")
        if (status != SHIFT_CLOSED) return OperationResult(false, "Не вдалося закрити зміну. $status")
        shiftId = ""
        shiftOpenedAt = ""

        val reportId = XMap(closed.text("z_report")).text("id")
        if (reportId.isBlank()) return OperationResult(true)
        return getReportFile(fiscalOptions, reportId)
    }

    override suspend fun createXReport(fiscalOptions: FiscalOptions): OperationResult {
        if (shiftId.isBlank()) return OperationResult(false, "Немає відкритої зміни")
        val response = callApi {
            build().createXReport()
        }
        if (response !is ApiResult.Ok) return failure(response)
        return getReportFile(fiscalOptions, response.data.text("id"))
    }

    private suspend fun getReportFile(fiscalOptions: FiscalOptions, id: String): OperationResult {
        if (fiscalOptions.useTextPrinter) {
            return download("$id.txt", "Помилка отримання звіту.") {
                build().getReportText(id, fiscalOptions.printAreaWidth)
            }
        }
        return download("$id.png", "Помилка отримання звіту.") {
            build().getReportPng(id)
        }
    }

    /**
     * Registers the receipt for an order, or picks up the outcome of an earlier attempt.
     * A new POST goes out only after the server has said the receipt does not exist:
     * without that answer a second submission is a guess about fiscal data.
     */
    override suspend fun createReceipt(fiscalOptions: FiscalOptions): OperationResult {
        val id = fiscalOptions.orderGuid
        if (token.isBlank()) return OperationResult(false, NOT_AUTHORIZED)

        return when (val existing = readReceipt(id)) {
            ReceiptStatus.NotFound -> submitReceipt(id)
            ReceiptStatus.Processing -> settleReceipt(id, awaitReceipt(id))
            else -> settleReceipt(id, existing)
        }
    }

    private suspend fun submitReceipt(id: String): OperationResult {
        if (shiftId.isBlank()) return OperationResult(false, "Немає відкритої зміни")

        val order = orderRepository.getOrder(id)
            ?: return OperationResult(false, "Не знайдено документ")

        val receipt = buildReceipt(order, orderRepository.getContent(id))

        // Locked before the request leaves: if the response or the process is lost, the
        // order must already match what the server may have registered.
        orderRepository.setFiscalState(id, OrderFiscalState.PENDING)

        val response = callApi {
            build().createReceipt(receipt)
        }
        if (response !is ApiResult.Failure) return settleReceipt(id, awaitReceipt(id))

        // A failed POST does not mean there is no receipt: the response may be lost, or an
        // earlier attempt may have landed (the server then answers receipt.already_exists).
        // Only the receipt's own status decides, and only a refusal with no receipt behind
        // it releases the order.
        val status = readReceipt(id)
        return when {
            status is ReceiptStatus.Done || status is ReceiptStatus.Failed -> settleReceipt(id, status)
            status == ReceiptStatus.Processing -> settleReceipt(id, awaitReceipt(id))
            status == ReceiptStatus.NotFound && response is ApiResult.HttpError && response.code in 400..499 -> {
                orderRepository.setFiscalState(id, OrderFiscalState.NONE)
                reportRejectedReceipt(receipt.toString(), response.message)
                OperationResult(false, "Не вдалося створити чек. ${response.message}")
            }
            else -> OperationResult(false, RECEIPT_UNCONFIRMED)
        }
    }

    /**
     * Resolves an order left without a known outcome. Unlike [createReceipt] this never
     * sends a receipt: it may run just because the order was opened.
     */
    override suspend fun checkReceipt(fiscalOptions: FiscalOptions): OperationResult {
        val id = fiscalOptions.orderGuid
        if (token.isBlank()) return OperationResult(false, NOT_AUTHORIZED)

        val status = when (val current = readReceipt(id)) {
            ReceiptStatus.Processing -> awaitReceipt(id)
            else -> current
        }
        return when (status) {
            ReceiptStatus.NotFound -> {
                orderRepository.setFiscalState(id, OrderFiscalState.NONE)
                OperationResult(false, "Чек не зареєстровано. Замовлення можна змінити або провести знову")
            }
            else -> settleReceipt(id, status).let {
                if (it.success) it.copy(receiptId = "") else it
            }
        }
    }

    private suspend fun settleReceipt(id: String, status: ReceiptStatus): OperationResult {
        return when (status) {
            is ReceiptStatus.Done -> {
                // Done here, not by the screen: the user may have left it long ago.
                orderRepository.markFiscalRegistered(id)
                refreshOfflineMode()
                OperationResult(true, offlineNotice(status), receiptId = id)
            }
            is ReceiptStatus.Failed -> {
                orderRepository.setFiscalState(id, OrderFiscalState.FAILED)
                OperationResult(
                    false,
                    "Чек не зареєстровано (${status.status}). ${status.reason} Створіть копію замовлення і проведіть її"
                        .replace("  ", " ")
                )
            }
            ReceiptStatus.Processing -> {
                orderRepository.setFiscalState(id, OrderFiscalState.PENDING)
                refreshOfflineMode()
                OperationResult(false, RECEIPT_UNCONFIRMED)
            }
            ReceiptStatus.NotFound -> OperationResult(false, RECEIPT_UNCONFIRMED)
            is ReceiptStatus.Unknown -> OperationResult(false, "Не вдалося перевірити чек. ${status.message}")
        }
    }

    // Checkbox changes this on its own, so the last status check goes stale during a
    // working day. A failure here keeps the last known value.
    private suspend fun refreshOfflineMode() {
        val response = callApi { build().checkStatus() }
        if (response is ApiResult.Ok) offlineMode = response.data.getBoolean("offline_mode")
    }

    private fun offlineNotice(status: ReceiptStatus.Done): String =
        if (status.createdOffline) OFFLINE_RECEIPT else ""

    // XMap holds a nested transaction as a JSON string.
    private fun transactionError(data: XMap, key: String): String =
        XMap(data.text(key)).text("response_error_message")

    private suspend fun readReceipt(id: String): ReceiptStatus {
        return when (val response = callApi { build().getReceipt(id) }) {
            is ApiResult.Ok -> when (val status = response.data.text("status")) {
                RECEIPT_DONE -> ReceiptStatus.Done(response.data.getBoolean("is_created_offline"))
                RECEIPT_CREATED -> ReceiptStatus.Processing
                in RECEIPT_FAILED -> ReceiptStatus.Failed(status, transactionError(response.data, "transaction"))
                else -> ReceiptStatus.Unknown("Невідомий статус чека: $status")
            }
            // Not in the API spec; confirmed on a live test register (base.not_found).
            is ApiResult.HttpError ->
                if (response.code == 404) ReceiptStatus.NotFound else ReceiptStatus.Unknown(response.message)
            is ApiResult.NetworkError -> ReceiptStatus.Unknown(response.message)
        }
    }

    // Waits for a final status. Right after a POST the receipt may not be readable yet,
    // and a failed poll is not an answer, so only Done and Failed end the wait early.
    private suspend fun awaitReceipt(id: String): ReceiptStatus {
        var settled: ReceiptStatus = ReceiptStatus.Processing
        withTimeoutOrNull(pollTimeoutMs) {
            while (settled == ReceiptStatus.Processing) {
                val status = readReceipt(id)
                if (status is ReceiptStatus.Done || status is ReceiptStatus.Failed) {
                    settled = status
                } else {
                    delay(pollIntervalMs)
                }
            }
        }
        return settled
    }

    override suspend fun getReceipt(fiscalOptions: FiscalOptions): OperationResult {
        if (fiscalOptions.useTextPrinter) return getReceiptText(fiscalOptions)

        val id = fiscalOptions.orderGuid
        if (id.isBlank()) return OperationResult(false, "Не вказано ID чека")
        return download("$id.png", "Помилка отримання чека.") {
            build().getReceiptPng(id)
        }
    }

    override suspend fun getReceiptText(fiscalOptions: FiscalOptions): OperationResult {
        val id = fiscalOptions.orderGuid
        if (id.isBlank()) return OperationResult(false, "Не вказано ID чека")
        return download("$id.txt", "Помилка отримання чека.") {
            build().getReceiptTxt(id, fiscalOptions.printAreaWidth)
        }
    }

    /**
     * Cash in or out. A service receipt belongs to no document, so nothing else stops the
     * cashier from repeating it after a lost response. Its id is stored until the outcome
     * is known, and a new operation is refused while the previous one is unresolved.
     */
    override suspend fun createServiceReceipt(fiscalOptions: FiscalOptions): OperationResult {
        val pendingId = preferences.getString(PREF_PENDING_SERVICE_ID, "").orEmpty()
        if (pendingId.isNotBlank()) {
            val pendingValue = preferences.getInt(PREF_PENDING_SERVICE_VALUE, 0)
            when (val status = readReceipt(pendingId)) {
                is ReceiptStatus.Done -> {
                    clearPendingServiceReceipt()
                    return OperationResult(
                        false,
                        "Попередню службову операцію на суму ${formatSum(pendingValue)} вже зареєстровано. " +
                            "Нову операцію не створено. Перевірте суму і за потреби повторіть"
                    )
                }
                ReceiptStatus.NotFound, is ReceiptStatus.Failed -> clearPendingServiceReceipt()
                ReceiptStatus.Processing -> return OperationResult(false, serviceUnconfirmed(pendingValue))
                is ReceiptStatus.Unknown -> return OperationResult(false, "${serviceUnconfirmed(pendingValue)}. ${status.message}")
            }
        }

        if (shiftId.isBlank()) return OperationResult(false, "Немає відкритої зміни")
        val receipt = ServiceReceipt(
            id = UUID.randomUUID().toString(),
            payment = Payment(
                        type = "CASH",
                        value = fiscalOptions.value,
                ),
        )
        preferences.edit(commit = true) {
            putString(PREF_PENDING_SERVICE_ID, receipt.id)
            putInt(PREF_PENDING_SERVICE_VALUE, fiscalOptions.value)
        }

        val response = callApi {
            build().createServiceReceipt(receipt)
        }
        if (response is ApiResult.HttpError && response.code in 400..499) {
            clearPendingServiceReceipt()
            return OperationResult(false, "Не вдалося створити чек. ${response.message}")
        }
        if (response !is ApiResult.Ok) {
            return OperationResult(false, "${serviceUnconfirmed(fiscalOptions.value)}. ${(response as ApiResult.Failure).message}")
        }

        return when (val status = awaitReceipt(receipt.id)) {
            is ReceiptStatus.Done -> {
                clearPendingServiceReceipt()
                refreshOfflineMode()
                OperationResult(true, offlineNotice(status), receiptId = receipt.id)
            }
            is ReceiptStatus.Failed -> {
                clearPendingServiceReceipt()
                OperationResult(false, "Помилка реєстрації чека. ${status.status} ${status.reason}".trim())
            }
            else -> OperationResult(false, serviceUnconfirmed(fiscalOptions.value))
        }
    }

    private fun clearPendingServiceReceipt() {
        preferences.edit(commit = true) {
            remove(PREF_PENDING_SERVICE_ID)
            remove(PREF_PENDING_SERVICE_VALUE)
        }
    }

    private fun serviceUnconfirmed(value: Int) =
        "Результат службової операції на суму ${formatSum(value)} ще невідомий. Повторіть спробу, щоб його перевірити"

    private fun formatSum(value: Int) = String.format(Locale.ROOT, "%.2f", value / 100.0)

    private suspend fun download(
        fileName: String,
        errorPrefix: String,
        request: suspend () -> ResponseBody,
    ): OperationResult {
        return try {
            saveFileData(request(), File(options?.fileDir, fileName))
            OperationResult(true, fileId = fileName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            OperationResult(false, "$errorPrefix ${noConnection(e).message}")
        } catch (e: Exception) {
            OperationResult(false, "$errorPrefix ${e.message}")
        }
    }

    // Through a temporary file, so a dropped connection cannot leave a truncated
    // receipt in the cache under its final name.
    private suspend fun saveFileData(response: ResponseBody, file: File) {
        withContext(Dispatchers.IO) {
            val partial = File(file.path + ".part")
            response.use { body ->
                partial.outputStream().use { output -> body.byteStream().copyTo(output) }
            }
            if (!partial.renameTo(file)) {
                partial.delete()
                throw IllegalStateException("Файл не збережено")
            }
        }
    }

    private suspend fun getShift(): OperationResult {
        val response = callApi {
            val shift = build().getCashierShift()
            if (!shift.isSuccessful) throw HttpException(shift)
            shift.body()
        }
        if (response !is ApiResult.Ok) return failure(response)
        applyShift(response.data)
        return OperationResult(true)
    }

    private suspend fun callApi(action: suspend () -> Map<String, Any>?): ApiResult {
        return try {
            ApiResult.Ok(XMap(action() ?: emptyMap<String, Any>()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            if (e.code() == 401) token = ""
            ApiResult.HttpError(e.code(), readErrorMessage(e))
        } catch (e: ProtocolException) {
            // The sign-out response breaks HTTP: a 205 that has a body. It is a success.
            if (e.message?.contains("HTTP 205") == true) {
                ApiResult.Ok(XMap(emptyMap<String, Any>()))
            } else {
                noConnection(e)
            }
        } catch (e: Exception) {
            noConnection(e)
        }
    }

    // The cashier gets a plain message; hosts and exception text go to the log.
    private fun noConnection(e: Exception): ApiResult.NetworkError {
        logNetworkError(e.toString())
        return ApiResult.NetworkError(if (e is SocketTimeoutException) TIMEOUT else NO_CONNECTION)
    }

    private fun failure(result: ApiResult): OperationResult {
        return OperationResult(false, (result as? ApiResult.Failure)?.message.orEmpty())
    }

    // The body may be an HTML page from a proxy, which has no message to show.
    private fun readErrorMessage(e: HttpException): String {
        val errorBody = e.response()?.errorBody()?.string().orEmpty()
        return XMap(errorBody).text("message").ifBlank { "HTTP ${e.code()}" }
    }

    // XMap keeps a JSON null as the text "null".
    private fun XMap.text(key: String): String = getString(key).takeUnless { it == "null" }.orEmpty()

    private companion object {
        const val SHIFT_OPENED = "OPENED"
        const val SHIFT_CLOSING = "CLOSING"
        const val SHIFT_CLOSED = "CLOSED"
        val SHIFT_IN_PROGRESS = setOf("CREATED", "OPENING", SHIFT_CLOSING)

        const val RECEIPT_CREATED = "CREATED"
        const val RECEIPT_DONE = "DONE"
        val RECEIPT_FAILED = setOf("ERROR", "CANCELLATION", "CANCELLED")

        const val PREF_PENDING_SERVICE_ID = "fiscal_pending_service_id"
        const val PREF_PENDING_SERVICE_VALUE = "fiscal_pending_service_value"

        const val NO_CONNECTION = "Немає зв'язку із сервером фіскалізації"
        const val TIMEOUT = "Таймаут з'єднання з сервером фіскалізації"
        const val NOT_AUTHORIZED = "Касира не авторизовано"
        const val OFFLINE_RECEIPT =
            "Немає зв'язку з податковою: чек створено в офлайн-режимі, Checkbox передасть його після відновлення зв'язку"
        const val RECEIPT_UNCONFIRMED =
            "Результат реєстрації чека ще невідомий. Замовлення заблоковано, повторіть спробу пізніше"
    }
}
