package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.data.local.entity.LOrderContent
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderContent
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.extensions.PriceCalculator
import ua.com.programmer.agentventa.extensions.round
import ua.com.programmer.agentventa.extensions.roundToInt
import ua.com.programmer.agentventa.fake.FakeOrderRepository
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalOptions
import ua.com.programmer.agentventa.presentation.features.fiscal.OperationResult
import java.io.File
import java.util.Properties
import java.util.UUID
import kotlin.random.Random

/**
 * Runs the real client against the real Checkbox API on a test cash register. This creates
 * receipts and opens and closes a shift, so it is skipped unless asked for:
 *
 *   CHECKBOX_LIVE=1 ./gradlew :app:testStandartDebugUnitTest --tests '*CheckboxLiveTest'
 *
 * Needs CHECKBOX_PIN, CHECKBOX_LICENSE and CHECKBOX_DEVICE_ID in local.properties, and
 * refuses to run unless the server reports the register as a test one. The results go to
 * app/build/checkbox-live-report.txt. Credentials are never written anywhere.
 *
 * CHECKBOX_DEVICE_ID must be the fiscalDeviceId the app uses for this register. Checkbox ties
 * a register to the first X-Device-ID it sees and answers 409 base.device_id to any other,
 * so a made-up id locks the app out, and signing out does not release it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class CheckboxLiveTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private val baseUrl = "https://api.checkbox.in.ua/"
    private val http = OkHttpClient()
    private val report = StringBuilder()
    private val failures = mutableListOf<String>()
    private var rawToken = ""

    private val props = Properties().apply {
        File("../local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
    }
    private val license = props.getProperty("CHECKBOX_LICENSE").orEmpty()
    private val pin = props.getProperty("CHECKBOX_PIN").orEmpty()
    private val deviceId = props.getProperty("CHECKBOX_DEVICE_ID").orEmpty()

    private val orders = object : FakeOrderRepository() {
        override suspend fun getContent(guid: String): List<LOrderContent> =
            super.getContent(guid).map {
                it.copy(code = it.productGuid, description = "Тестовий товар ${it.productGuid}")
            }
    }

    private lateinit var checkbox: Checkbox
    private val options get() = FiscalOptions(
        fiscalNumber = license,
        cashier = pin,
        deviceId = deviceId,
        fileDir = tempDir.root,
    )

    private fun log(line: String) {
        report.appendLine(line)
        println(line)
    }

    private fun check(name: String, passed: Boolean, detail: String = "") {
        log("${if (passed) "PASS" else "FAIL"}  $name  $detail".trimEnd())
        if (!passed) failures.add(name)
    }

    private fun raw(method: String, path: String, body: String? = null): Pair<Int, String> {
        val builder = Request.Builder()
            .url(baseUrl + path)
            .header("X-Client-Name", "ua.com.programmer.agentventa")
            .header("X-Client-Version", "v0.1")
            .header("X-License-Key", license)
            .header("X-Device-ID", deviceId)
        if (rawToken.isNotBlank()) builder.header("Authorization", "Bearer $rawToken")
        builder.method(method, body?.toRequestBody("application/json".toMediaType()))
        return http.newCall(builder.build()).execute().use { it.code to it.body.string() }
    }

    private fun json(text: String): JsonObject =
        runCatching { JsonParser.parseString(text).asJsonObject }.getOrDefault(JsonObject())

    private fun JsonObject.int(key: String): Int? =
        get(key)?.takeUnless { it.isJsonNull }?.asInt

    private fun clip(text: String) = text.replace("\n", " ").take(300)

    private fun line(price: Double, quantity: Double, percent: Double, index: Int): OrderContent {
        val result = PriceCalculator.calculateLineWithDiscount(price, quantity, percent)
        return OrderContent(
            orderGuid = "",
            productGuid = "t$index",
            price = price,
            quantity = quantity,
            sum = result.sum,
            discount = result.discount,
        )
    }

    private data class Spec(val price: Double, val quantity: Double, val percent: Double = 0.0)

    private fun newOrder(payment: String, specs: List<Spec>, isReturn: Int = 0, priceOverride: Double? = null): String {
        val guid = UUID.randomUUID().toString()
        val lines = specs.mapIndexed { i, s -> line(s.price, s.quantity, s.percent, i).copy(orderGuid = guid) }
        orders.addOrder(
            Order(
                guid = guid,
                isFiscal = 1,
                paymentType = payment,
                isReturn = isReturn,
                price = priceOverride ?: lines.sumOf { it.sum }.round(2),
                quantity = lines.sumOf { it.quantity },
            )
        )
        orders.addOrderContent(guid, lines)
        return guid
    }

    private fun describe(receipt: JsonObject): String {
        val goods = receipt.getAsJsonArray("goods")?.joinToString(";") { item ->
            val g = item.asJsonObject
            val discounts = g.getAsJsonArray("discounts")?.joinToString(",") { d ->
                val o = d.asJsonObject
                "${o.get("type")?.asString}/${o.get("mode")?.asString}/value=${o.get("value")}/sum=${o.get("sum")}"
            }
            "total=${g.get("total_sum")} sum=${g.get("sum")} [$discounts]"
        }
        return "status=${receipt.get("status")} total_sum=${receipt.get("total_sum")} " +
            "total_payment=${receipt.get("total_payment")} total_rest=${receipt.get("total_rest")} " +
            "round_sum=${receipt.get("round_sum")} offline=${receipt.get("is_created_offline")} goods=$goods"
    }

    /** Registers an order through the client and checks what the server ended up with. */
    private suspend fun sale(name: String, payment: String, specs: List<Spec>, isReturn: Int = 0): String {
        val guid = newOrder(payment, specs, isReturn)
        val expected = orders.getOrder(guid)!!.price.roundToInt(100)
        val result = checkbox.createReceipt(options.copy(orderGuid = guid))
        val receipt = json(raw("GET", "api/v1/receipts/$guid").second)
        log("      $name: expected=$expected result=${result.success} '${clip(result.message)}' ${describe(receipt)}")
        check(
            name,
            result.success &&
                receipt.int("total_sum") == expected &&
                receipt.int("total_payment") == expected &&
                (receipt.int("total_rest") ?: 0) == 0 &&
                orders.getOrder(guid)!!.fiscalState == OrderFiscalState.REGISTERED,
            "total_sum=${receipt.int("total_sum")} expected=$expected",
        )
        return guid
    }

    @Test
    fun `full working day on the test cash register`() = runBlocking<Unit> {
        assumeTrue("set CHECKBOX_LIVE=1 to run", System.getenv("CHECKBOX_LIVE") == "1")
        assumeTrue(
            "no credentials in local.properties",
            license.isNotBlank() && pin.isNotBlank() && deviceId.isNotBlank(),
        )

        val info = json(raw("GET", "api/v1/cash-registers/info").second)
        assumeTrue("not a test cash register", info.get("is_test")?.asBoolean == true)
        log("Register: is_test=${info.get("is_test")} offline=${info.get("offline_mode")} has_shift=${info.get("has_shift")}")

        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("checkbox_live", 0)
        checkbox = Checkbox(orders, prefs, reportRejectedReceipt = { _, message -> log("      rejected: ${clip(message)}") })
        checkbox.init(options)

        try {
            runDay()
        } finally {
            closeDay()
            File("build/checkbox-live-report.txt").writeText(report.toString())
        }
        assertThat(failures).isEmpty()
    }

    private suspend fun runDay() {
        val login = checkbox.cashierLogin(options)
        check("login with PIN", login.success && checkbox.currentState().authorized, clip(login.message))
        val rawLogin = raw("POST", "api/v1/cashier/signinPinCode", Gson().toJson(CashierPin(pin)))
        rawToken = json(rawLogin.second).get("access_token")?.asString.orEmpty()
        check("separate session for checking the server side", rawToken.isNotBlank(), "HTTP ${rawLogin.first}")
        // Everything below reads the server's view through this session, so without it
        // the results would say nothing.
        assumeTrue("no session for checking the server side", rawToken.isNotBlank())

        val missing = raw("GET", "api/v1/receipts/${UUID.randomUUID()}")
        log("INFO  receipt that does not exist: HTTP ${missing.first} ${clip(missing.second)}")
        check("missing receipt is a 4xx the client reads as not found", missing.first in 400..499 && missing.first !in setOf(401, 403, 408, 429))

        log("INFO  shift after login: ${checkbox.currentState().shiftOpened}")
        if (!checkbox.currentState().shiftOpened) {
            val open = checkbox.openShift(options)
            check("open shift", open.success && checkbox.currentState().shiftOpened, clip(open.message))
        }

        // The assumption everything else rests on: a VALUE discount is in kopecks.
        sale("discount 10% on 100.00, cashless", "CARD", listOf(Spec(100.0, 1.0, -10.0)))
        sale("discount 10% on 100.00, cash", "CASH", listOf(Spec(100.0, 1.0, -10.0)))
        sale("surcharge 5% on 100.00", "CARD", listOf(Spec(100.0, 1.0, 5.0)))
        sale("no discount", "CARD", listOf(Spec(100.0, 2.0)))
        sale("three lines with a fractional discount", "CARD", List(3) { Spec(10.0, 1.0, -3.335) })
        sale("mixed lines, some without a discount", "CARD", listOf(Spec(10.0, 1.0, -3.335), Spec(50.0, 1.0), Spec(10.0, 1.0, -3.335)))

        // How the server rounds a line with a fractional quantity.
        sale("fractional quantity, half kopeck", "CARD", listOf(Spec(0.33, 1.5)))
        sale("fractional quantity, two half kopecks", "CARD", listOf(Spec(0.33, 1.5), Spec(0.33, 1.5)))
        sale("fractional quantity with a discount", "CARD", listOf(Spec(33.33, 0.125, -7.5)))
        sale("weight goods", "CARD", listOf(Spec(137.45, 2.375, -12.5), Spec(89.99, 0.733)))

        // Cash with kopecks: does the server expect rounding_mode?
        sale("cash with kopecks", "CASH", listOf(Spec(90.37, 1.0)))
        sale("cash with kopecks and a discount", "CASH", listOf(Spec(100.37, 1.0, -3.0)))

        val random = Random(20261102)
        repeat(8) { round ->
            val specs = List(random.nextInt(1, 6)) {
                Spec(
                    price = random.nextInt(100, 500000) / 100.0,
                    quantity = random.nextInt(1, 20000) / 1000.0,
                    percent = random.nextInt(-3000, 1000) / 100.0,
                )
            }
            sale("random order #$round", "CARD", specs)
        }

        lostResponse()
        duplicateId()
        refusal()
        returns()
        serviceReceipts()
        downloads()
        statusAndReport()
    }

    private suspend fun lostResponse() {
        // The server registered the receipt, the app never heard back and locked the order.
        val pending = newOrder("CARD", listOf(Spec(55.5, 1.0, -10.0)))
        val payload = Gson().toJson(buildReceipt(orders.getOrder(pending)!!, orders.getContent(pending)))
        val posted = raw("POST", "api/v1/receipts/sell", payload)
        log("INFO  direct POST: HTTP ${posted.first}")
        check("receipt registered behind the client's back", posted.first in 200..299, "HTTP ${posted.first}")
        orders.setFiscalState(pending, OrderFiscalState.PENDING)

        val resolved = checkbox.checkReceipt(options.copy(orderGuid = pending))
        check(
            "locked order finds its receipt when opened",
            resolved.success && orders.getOrder(pending)!!.isProcessed == 1,
            clip(resolved.message),
        )

        val again = newOrder("CARD", listOf(Spec(66.6, 1.0)))
        val againPayload = Gson().toJson(buildReceipt(orders.getOrder(again)!!, orders.getContent(again)))
        check("second receipt registered behind the client's back", raw("POST", "api/v1/receipts/sell", againPayload).first in 200..299)
        orders.setFiscalState(again, OrderFiscalState.PENDING)
        val retried = checkbox.createReceipt(options.copy(orderGuid = again))
        check(
            "retrying a locked order picks up the receipt",
            retried.success && orders.getOrder(again)!!.fiscalState == OrderFiscalState.REGISTERED,
            clip(retried.message),
        )

        val unknown = newOrder("CARD", listOf(Spec(1.0, 1.0)))
        orders.setFiscalState(unknown, OrderFiscalState.PENDING)
        val released = checkbox.checkReceipt(options.copy(orderGuid = unknown))
        check(
            "locked order with no receipt is released, nothing sent",
            !released.success && orders.getOrder(unknown)!!.fiscalState == OrderFiscalState.NONE &&
                raw("GET", "api/v1/receipts/$unknown").first in 400..499,
            clip(released.message),
        )
    }

    private suspend fun duplicateId() {
        val guid = sale("receipt for the duplicate id check", "CARD", listOf(Spec(12.0, 1.0)))
        val payload = Gson().toJson(buildReceipt(orders.getOrder(guid)!!, orders.getContent(guid)))
        val duplicate = raw("POST", "api/v1/receipts/sell", payload)
        log("INFO  second POST with the same id: HTTP ${duplicate.first} ${clip(duplicate.second)}")
        check(
            "server refuses a second receipt with the same id",
            duplicate.first in 400..499 && duplicate.first !in setOf(401, 403),
            "HTTP ${duplicate.first}",
        )

        val again = checkbox.createReceipt(options.copy(orderGuid = guid))
        check("saving a registered order again succeeds", again.success, clip(again.message))
    }

    private suspend fun refusal() {
        // Payment below the receipt total, which the server should turn down outright.
        val guid = newOrder("CARD", listOf(Spec(100.0, 1.0)), priceOverride = 50.0)
        val result = checkbox.createReceipt(options.copy(orderGuid = guid))
        log("INFO  underpaid receipt: result=${result.success} '${clip(result.message)}'")
        check(
            "explicit refusal releases the order",
            !result.success && orders.getOrder(guid)!!.fiscalState == OrderFiscalState.NONE,
        )
    }

    private suspend fun returns() {
        val guid = newOrder("CASH", listOf(Spec(100.0, 1.0, -10.0)), isReturn = 1)
        val result = checkbox.createReceipt(options.copy(orderGuid = guid))
        val receipt = json(raw("GET", "api/v1/receipts/$guid").second)
        log("INFO  return with a discount: result=${result.success} '${clip(result.message)}' state=${orders.getOrder(guid)!!.fiscalState} ${describe(receipt)}")
    }

    private suspend fun serviceReceipts() {
        val cashIn = checkbox.createServiceReceipt(options.copy(value = 50000))
        check("cash in 500.00", cashIn.success && cashIn.receiptId.isNotBlank(), clip(cashIn.message))
        val cashOut = checkbox.createServiceReceipt(options.copy(value = -20000))
        check("cash out 200.00", cashOut.success && cashOut.receiptId.isNotBlank(), clip(cashOut.message))
        if (cashIn.receiptId.isNotBlank()) {
            log("INFO  cash in on the server: ${describe(json(raw("GET", "api/v1/receipts/${cashIn.receiptId}").second))}")
        }
    }

    private suspend fun downloads() {
        val guid = sale("receipt for the file downloads", "CARD", listOf(Spec(20.0, 1.0, -10.0)))
        val png = checkbox.getReceipt(options.copy(orderGuid = guid))
        check("receipt PNG", png.success && File(tempDir.root, png.fileId).length() > 0, clip(png.message))
        val text = checkbox.getReceiptText(options.copy(orderGuid = guid, printAreaWidth = 32))
        check("receipt text", text.success && File(tempDir.root, text.fileId).length() > 0, clip(text.message))
        if (text.success) log("INFO  receipt text:\n${File(tempDir.root, text.fileId).readText()}")
    }

    private suspend fun statusAndReport() {
        val status = checkbox.checkStatus(options)
        val state = checkbox.currentState()
        check("status keeps the shift", status.success && state.shiftOpened, clip(status.message))
        log("INFO  state: authorized=${state.authorized} offline=${state.offline} shift=${state.shiftOpened} since=${state.shiftOpenedAt}")

        val xReport: OperationResult = checkbox.createXReport(options)
        check("X report", xReport.success && File(tempDir.root, xReport.fileId).length() > 0, clip(xReport.message))
    }

    private suspend fun closeDay() {
        // Reported separately so a failed status check cannot leave the shift open again.
        val serverShift = raw("GET", "api/v1/cashier/shift")
        log("INFO  server shift before closing: HTTP ${serverShift.first} status=${json(serverShift.second).get("status")}")
        if (checkbox.currentState().shiftOpened) {
            val close = checkbox.closeShift(options)
            check(
                "close shift with a Z report",
                close.success && close.fileId.isNotBlank() && !checkbox.currentState().shiftOpened,
                "file=${close.fileId.isNotBlank()} ${clip(close.message)}",
            )
        }
        val noShift = raw("GET", "api/v1/cashier/shift")
        log("INFO  server shift after closing: HTTP ${noShift.first} body=${clip(noShift.second)}")
        val status = checkbox.checkStatus(options)
        check(
            "status after closing sees no shift",
            status.success && !checkbox.currentState().shiftOpened,
            clip(status.message),
        )

        val logout = checkbox.cashierLogout(options)
        check("logout", logout.success && !checkbox.currentState().authorized, clip(logout.message))
        log(if (failures.isEmpty()) "ALL PASSED" else "FAILED: $failures")
    }
}
