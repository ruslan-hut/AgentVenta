package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderContent
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.fake.FakeOrderRepository
import ua.com.programmer.agentventa.presentation.features.fiscal.FiscalOptions
import ua.com.programmer.agentventa.presentation.features.fiscal.OperationResult
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Checkbox under unstable network conditions, over real HTTP against a scripted local
 * server: dropped connections, HTML error pages, and receipts stuck in processing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class CheckboxTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private lateinit var server: ScriptedServer
    private lateinit var prefs: SharedPreferences
    private lateinit var checkbox: Checkbox
    private val orders = FakeOrderRepository()
    private val rejected = CopyOnWriteArrayList<String>()
    private val networkErrors = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        server = ScriptedServer()
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("checkbox_test", 0)
        prefs.edit().clear().commit()
        checkbox = newService()
        orders.addOrder(
            Order(guid = ORDER, isFiscal = 1, paymentType = "CASH", price = 100.0, quantity = 2.0)
        )
        orders.addOrderContent(
            ORDER,
            listOf(OrderContent(orderGuid = ORDER, productGuid = "p-1", price = 50.0, quantity = 2.0, sum = 100.0))
        )
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun newService() = Checkbox(
        orderRepository = orders,
        preferences = prefs,
        dns = Dns.SYSTEM,
        baseUrl = "http://127.0.0.1:${server.port}/",
        pollIntervalMs = 5,
        pollTimeoutMs = 300,
        logNetworkError = { networkErrors.add(it) },
        reportRejectedReceipt = { _, message -> rejected.add(message) },
    )

    private val options get() = FiscalOptions(
        fiscalNumber = "LICENSE",
        cashier = "1234",
        orderGuid = ORDER,
        fileDir = tempDir.root,
    )

    private fun openSession() = runBlocking {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":false}"""))
        server.on(CASHIER_SHIFT, Reply(body = OPENED_SHIFT))
        assertThat(checkbox.cashierLogin(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
        server.requests.clear()
    }

    private suspend fun order() = orders.getOrder(ORDER)!!

    private fun posts() = server.requests.count { it == POST_RECEIPT }

    // --- Registering a sale ---

    @Test
    fun `new receipt is registered and the order processed by the service itself`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, CREATED, DONE)
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(result.receiptId).isEqualTo(ORDER)
        assertThat(posts()).isEqualTo(1)
        assertThat(order().isProcessed).isEqualTo(1)
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
    }

    @Test
    fun `order with a discount reaches the server with it on the wire`() = runBlocking<Unit> {
        openSession()
        orders.updateDocument(order().copy(price = 90.0))
        orders.addOrderContent(
            ORDER,
            listOf(OrderContent(orderGuid = ORDER, productGuid = "p-1", price = 50.0, quantity = 2.0, sum = 90.0, discount = -10.0)),
        )
        server.on(GET_RECEIPT, NOT_FOUND, DONE)
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))

        assertThat(checkbox.createReceipt(options).success).isTrue()

        val body = JsonParser.parseString(server.bodies.first { it.first == POST_RECEIPT }.second).asJsonObject
        val discount = body.getAsJsonArray("goods")[0].asJsonObject.getAsJsonArray("discounts")[0].asJsonObject
        assertThat(discount.get("type").asString).isEqualTo("DISCOUNT")
        assertThat(discount.get("mode").asString).isEqualTo("VALUE")
        assertThat(discount.get("value").asInt).isEqualTo(1000)
        assertThat(body.getAsJsonArray("payments")[0].asJsonObject.get("value").asInt).isEqualTo(9000)
    }

    @Test
    fun `no connection on the first check sends nothing and leaves the order open`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, DROP)

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(result.message).isNotEmpty()
        assertThat(posts()).isEqualTo(0)
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.NONE)
    }

    @Test
    fun `cashier sees a plain message while the technical detail goes to the log`() = runBlocking<Unit> {
        openSession()
        server.close()

        val result = checkbox.createReceipt(options)

        assertThat(result.message).contains("Немає зв'язку")
        assertThat(result.message).doesNotContain("127.0.0.1")
        assertThat(result.message).doesNotContain("Exception")
        assertThat(networkErrors.single()).contains("127.0.0.1")
    }

    @Test
    fun `an HTML error page on the first check is not taken for an answer`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, HTML_502)

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(result.message).contains("502")
        assertThat(posts()).isEqualTo(0)
    }

    @Test
    fun `lost response locks the order and the retry picks up the registered receipt`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, NOT_FOUND, DONE)
        server.on(POST_RECEIPT, DROP)

        val first = checkbox.createReceipt(options)

        assertThat(first.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
        assertThat(order().isProcessed).isEqualTo(0)
        val postsAfterFirst = posts()

        val retry = checkbox.createReceipt(options)

        assertThat(retry.success).isTrue()
        assertThat(retry.receiptId).isEqualTo(ORDER)
        assertThat(posts()).isEqualTo(postsAfterFirst)
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
    }

    @Test
    fun `retry after a request that never arrived resends the same receipt`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, NOT_FOUND, NOT_FOUND, DONE)
        server.on(POST_RECEIPT, DROP, Reply(201, """{"status":"CREATED"}"""))

        checkbox.createReceipt(options)
        val retry = checkbox.createReceipt(options)

        assertThat(retry.success).isTrue()
        val bodies = server.bodies.filter { it.first == POST_RECEIPT }.map { JsonParser.parseString(it.second) }
        assertThat(bodies.size).isAtLeast(2)
        assertThat(bodies.toSet()).hasSize(1)
        assertThat(bodies.first().asJsonObject.get("id").asString).isEqualTo(ORDER)
    }

    @Test
    fun `server error on send stays locked because the outcome is unknown`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND)
        server.on(POST_RECEIPT, HTML_502)

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
    }

    @Test
    fun `explicit refusal unlocks the order`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND)
        server.on(POST_RECEIPT, Reply(422, """{"message":"Сума оплати менша"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(result.message).contains("Сума оплати менша")
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.NONE)
        assertThat(rejected).hasSize(1)
    }

    @Test
    fun `already existing receipt on send is picked up, not treated as a refusal`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, DONE)
        server.on(POST_RECEIPT, Reply(400, """{"code":"receipt.already_exists","message":"Вказаний id чеку вже існує"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
        assertThat(rejected).isEmpty()
    }

    @Test
    fun `refusal that cannot be double checked keeps the lock`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, DROP)
        server.on(POST_RECEIPT, Reply(400, """{"message":"Помилка"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
    }

    @Test
    fun `access errors on the first check are not taken for a missing receipt`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, Reply(403, """{"message":"Not authenticated"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(posts()).isEqualTo(0)
    }

    @Test
    fun `receipt stuck in processing ends the wait and stays locked`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, CREATED)
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))

        val result = withTimeout(WAIT_MS) { checkbox.createReceipt(options) }

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
        assertThat(order().isProcessed).isEqualTo(0)
    }

    @Test
    fun `dropped poll does not end the wait for the result`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, CREATED, DROP, HTML_502, DONE)
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
    }

    @Test
    fun `receipt refused by the server cannot be retried and stays unprocessed`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, Reply(body = """{"status":"ERROR"}"""))

        val first = checkbox.createReceipt(options)
        val second = checkbox.createReceipt(options)

        assertThat(first.success).isFalse()
        assertThat(second.success).isFalse()
        assertThat(posts()).isEqualTo(0)
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.FAILED)
        assertThat(order().isProcessed).isEqualTo(0)
    }

    @Test
    fun `failure while processing marks the order as failed`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, CREATED, Reply(body = """{"status":"ERROR"}"""))
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.FAILED)
    }

    @Test
    fun `a registered receipt is picked up even without a known open shift`() = runBlocking<Unit> {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":false}"""))
        server.on(CASHIER_SHIFT, Reply(body = "null"))
        checkbox.cashierLogin(options)
        server.on(GET_RECEIPT, DONE)

        assertThat(checkbox.createReceipt(options).success).isTrue()
    }

    @Test
    fun `without a session nothing is sent`() = runBlocking<Unit> {
        checkbox.init(options)

        assertThat(checkbox.createReceipt(options).success).isFalse()
        assertThat(server.requests).isEmpty()
    }

    // --- Checkbox has lost the tax service, the device still reaches Checkbox ---

    @Test
    fun `receipt issued while the tax service is down registers the order and tells the cashier`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, Reply(body = """{"status":"DONE","is_created_offline":true}"""))
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":true}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(result.receiptId).isEqualTo(ORDER)
        assertThat(result.message).contains("офлайн")
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
        assertThat(checkbox.currentState().offline).isTrue()
    }

    @Test
    fun `ordinary receipt carries no offline notice and shows the register back online`() = runBlocking<Unit> {
        openSession()
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":true}"""))
        checkbox.checkStatus(options)
        assertThat(checkbox.currentState().offline).isTrue()

        server.on(GET_RECEIPT, NOT_FOUND, Reply(body = """{"status":"DONE","is_created_offline":false}"""))
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":false}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(result.message).isEmpty()
        assertThat(checkbox.currentState().offline).isFalse()
    }

    @Test
    fun `failed status refresh does not undo a registered receipt`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, DONE)
        server.on(STATUS, DROP)

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isTrue()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    @Test
    fun `slow processing during an outage reports the offline state and stays locked`() = runBlocking<Unit> {
        openSession()
        server.on(GET_RECEIPT, NOT_FOUND, CREATED)
        server.on(POST_RECEIPT, Reply(201, """{"status":"CREATED"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":true}"""))

        val result = checkbox.createReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
        assertThat(checkbox.currentState().offline).isTrue()
    }

    @Test
    fun `receipt refused by the server shows the reason it gave`() = runBlocking<Unit> {
        openSession()
        server.on(
            GET_RECEIPT,
            Reply(body = """{"status":"ERROR","transaction":{"response_error_message":"Немає резервних номерів"}}"""),
        )

        val result = checkbox.createReceipt(options)

        assertThat(result.message).contains("Немає резервних номерів")
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.FAILED)
    }

    @Test
    fun `service receipt issued offline tells the cashier`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, Reply(201, """{"status":"CREATED"}"""))
        server.on("GET /api/v1/receipts/", Reply(body = """{"status":"DONE","is_created_offline":true}"""))

        val result = checkbox.createServiceReceipt(serviceOptions)

        assertThat(result.success).isTrue()
        assertThat(result.message).contains("офлайн")
    }

    @Test
    fun `shift the server could not open shows the reason it gave`() = runBlocking<Unit> {
        openSessionWithoutShift()
        server.on("POST /api/v1/shifts", Reply(202, """{"status":"CREATED"}"""))
        server.on(
            "GET /api/v1/shifts/",
            Reply(body = """{"status":"CLOSED","initial_transaction":{"response_error_message":"Каса заблокована"}}"""),
        )

        val result = checkbox.openShift(options)

        assertThat(result.success).isFalse()
        assertThat(result.message).contains("Каса заблокована")
    }

    // --- Resolving a locked order when it is opened ---

    private suspend fun lockOrder() = orders.setFiscalState(ORDER, OrderFiscalState.PENDING)

    @Test
    fun `check finds the receipt registered and never sends one`() = runBlocking<Unit> {
        openSession()
        lockOrder()
        server.on(GET_RECEIPT, DONE)

        val result = checkbox.checkReceipt(options)

        assertThat(result.success).isTrue()
        // No receipt id: opening an order must not start the save-and-preview flow.
        assertThat(result.receiptId).isEmpty()
        assertThat(order().isProcessed).isEqualTo(1)
        assertThat(posts()).isEqualTo(0)
    }

    @Test
    fun `check that finds no receipt unlocks the order without sending it`() = runBlocking<Unit> {
        openSession()
        lockOrder()
        server.on(GET_RECEIPT, NOT_FOUND)

        val result = checkbox.checkReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.NONE)
        assertThat(posts()).isEqualTo(0)
    }

    @Test
    fun `check without connection keeps the lock`() = runBlocking<Unit> {
        openSession()
        lockOrder()
        server.on(GET_RECEIPT, DROP)

        val result = checkbox.checkReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(order().fiscalState).isEqualTo(OrderFiscalState.PENDING)
    }

    // --- Service receipts ---

    private val serviceOptions get() = options.copy(value = 5000)

    private fun serviceBodies() = server.bodies.filter { it.first == POST_SERVICE }.map {
        JsonParser.parseString(it.second).asJsonObject.get("id").asString
    }

    @Test
    fun `repeating a service receipt after a lost response does not register it twice`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, DROP)
        val first = checkbox.createServiceReceipt(serviceOptions)
        assertThat(first.success).isFalse()
        val postsAfterFirst = server.requests.count { it == POST_SERVICE }

        // The first request had in fact been registered.
        server.on("GET /api/v1/receipts/", DONE)
        val repeat = checkbox.createServiceReceipt(serviceOptions)

        assertThat(repeat.success).isFalse()
        assertThat(repeat.message).contains("50.00")
        assertThat(server.requests.count { it == POST_SERVICE }).isEqualTo(postsAfterFirst)
    }

    @Test
    fun `new service receipt is refused while the previous outcome cannot be checked`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, DROP)
        checkbox.createServiceReceipt(serviceOptions)
        val postsAfterFirst = server.requests.count { it == POST_SERVICE }

        server.on("GET /api/v1/receipts/", DROP)
        val repeat = checkbox.createServiceReceipt(serviceOptions.copy(value = 7000))

        assertThat(repeat.success).isFalse()
        assertThat(server.requests.count { it == POST_SERVICE }).isEqualTo(postsAfterFirst)
    }

    @Test
    fun `service receipt goes out once the previous one is known not to exist`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, DROP, Reply(201, """{"status":"CREATED"}"""))
        checkbox.createServiceReceipt(serviceOptions)
        val firstId = serviceBodies().first()

        server.on("GET /api/v1/receipts/$firstId", NOT_FOUND)
        server.on("GET /api/v1/receipts/", DONE)
        val repeat = checkbox.createServiceReceipt(serviceOptions)

        assertThat(repeat.success).isTrue()
        assertThat(serviceBodies().last()).isNotEqualTo(firstId)
    }

    @Test
    fun `pending service receipt survives a restart of the service`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, DROP)
        checkbox.createServiceReceipt(serviceOptions)
        val postsAfterFirst = server.requests.count { it == POST_SERVICE }

        checkbox = newService()
        openSession()
        server.on("GET /api/v1/receipts/", DONE)
        val repeat = checkbox.createServiceReceipt(serviceOptions)

        assertThat(repeat.success).isFalse()
        assertThat(server.requests.count { it == POST_SERVICE }).isEqualTo(0)
        assertThat(postsAfterFirst).isAtLeast(1)
    }

    @Test
    fun `refused service receipt leaves nothing pending`() = runBlocking<Unit> {
        openSession()
        server.on(POST_SERVICE, Reply(400, """{"message":"Недостатньо коштів"}"""), Reply(201, """{"status":"CREATED"}"""))
        server.on("GET /api/v1/receipts/", DONE)

        assertThat(checkbox.createServiceReceipt(serviceOptions).message).contains("Недостатньо коштів")
        assertThat(checkbox.createServiceReceipt(serviceOptions).success).isTrue()
        assertThat(serviceBodies()).hasSize(2)
    }

    // --- Session and shift state ---

    @Test
    fun `failed login keeps the valid session`() = runBlocking<Unit> {
        openSession()
        server.on(SIGN_IN, DROP)

        assertThat(checkbox.cashierLogin(options).success).isFalse()
        assertThat(checkbox.currentState().authorized).isTrue()
    }

    @Test
    fun `login reports a status check it could not complete`() = runBlocking<Unit> {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, DROP)

        val result = checkbox.cashierLogin(options)

        assertThat(result.success).isFalse()
        assertThat(checkbox.currentState().authorized).isTrue()
    }

    @Test
    fun `failed logout keeps the session`() = runBlocking<Unit> {
        openSession()
        server.on(SIGN_OUT, DROP)

        assertThat(checkbox.cashierLogout(options).success).isFalse()
        assertThat(checkbox.currentState().authorized).isTrue()
    }

    @Test
    fun `logout accepts the 205 with a body that the API returns`() = runBlocking<Unit> {
        openSession()
        server.on(SIGN_OUT, Reply(raw = "HTTP/1.1 205 Reset Content\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}"))

        assertThat(checkbox.cashierLogout(options).success).isTrue()
        assertThat(checkbox.currentState().authorized).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `status check without connection does not erase the shift or claim to be online`() = runBlocking<Unit> {
        openSession()
        server.on(STATUS, Reply(body = """{"has_shift":true,"offline_mode":true}"""))
        checkbox.checkStatus(options)
        assertThat(checkbox.currentState().offline).isTrue()

        server.on(STATUS, DROP)
        val result = checkbox.checkStatus(options)

        assertThat(result.success).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
        assertThat(checkbox.currentState().offline).isTrue()
    }

    @Test
    fun `open shift is found even though the register info says there is none`() = runBlocking<Unit> {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":false,"offline_mode":false}"""))
        server.on(CASHIER_SHIFT, Reply(body = OPENED_SHIFT))

        assertThat(checkbox.cashierLogin(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isTrue()

        assertThat(checkbox.checkStatus(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    @Test
    fun `cashier with no shift logs in cleanly, whether the body is null or empty`() = runBlocking<Unit> {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":false}"""))

        server.on(CASHIER_SHIFT, Reply(body = "null"))
        assertThat(checkbox.cashierLogin(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isFalse()

        server.on(CASHIER_SHIFT, Reply(code = 204, body = ""))
        assertThat(checkbox.checkStatus(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `shift closed elsewhere disappears on the next status check`() = runBlocking<Unit> {
        openSession()
        server.on(CASHIER_SHIFT, Reply(body = "null"))

        assertThat(checkbox.checkStatus(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `status check that fails on the shift request keeps the shift`() = runBlocking<Unit> {
        openSession()
        server.on(CASHIER_SHIFT, HTML_502)

        assertThat(checkbox.checkStatus(options).success).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    @Test
    fun `HTML error page is reported as a failure`() = runBlocking<Unit> {
        openSession()
        server.on(STATUS, HTML_502)

        val result = checkbox.checkStatus(options)

        assertThat(result.success).isFalse()
        assertThat(result.message).contains("502")
    }

    @Test
    fun `expired token shows as signed out`() = runBlocking<Unit> {
        openSession()
        server.on(STATUS, Reply(401, """{"message":"Invalid token"}"""))

        checkbox.checkStatus(options)

        assertThat(checkbox.currentState().authorized).isFalse()
    }

    // --- Opening and closing a shift ---

    private fun openSessionWithoutShift() = runBlocking {
        checkbox.init(options)
        server.on(SIGN_IN, Reply(body = """{"access_token":"token-1"}"""))
        server.on(STATUS, Reply(body = """{"has_shift":false}"""))
        server.on(CASHIER_SHIFT, Reply(body = "null"))
        checkbox.cashierLogin(options)
        server.requests.clear()
    }

    @Test
    fun `opening a shift waits through its intermediate statuses and a dropped poll`() = runBlocking<Unit> {
        openSessionWithoutShift()
        server.on("POST /api/v1/shifts", Reply(202, """{"status":"CREATED"}"""))
        server.on(
            "GET /api/v1/shifts/",
            Reply(body = """{"status":"CREATED"}"""),
            DROP,
            Reply(body = """{"status":"OPENING"}"""),
            Reply(body = OPENED_SHIFT),
        )

        assertThat(checkbox.openShift(options).success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    @Test
    fun `shift that ends up closed does not keep the wait running`() = runBlocking<Unit> {
        openSessionWithoutShift()
        server.on("POST /api/v1/shifts", Reply(202, """{"status":"CREATED"}"""))
        server.on("GET /api/v1/shifts/", Reply(body = """{"status":"CLOSED"}"""))

        val result = withTimeout(WAIT_MS) { checkbox.openShift(options) }

        assertThat(result.success).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `shift that never opens ends the wait`() = runBlocking<Unit> {
        openSessionWithoutShift()
        server.on("POST /api/v1/shifts", Reply(202, """{"status":"CREATED"}"""))
        server.on("GET /api/v1/shifts/", Reply(body = """{"status":"OPENING"}"""))

        val result = withTimeout(WAIT_MS) { checkbox.openShift(options) }

        assertThat(result.success).isFalse()
    }

    @Test
    fun `closing a shift takes the Z report from the final status`() = runBlocking<Unit> {
        openSession()
        server.on(CLOSE_SHIFT, Reply(202, """{"status":"CLOSING","z_report":null}"""))
        server.on(
            "GET /api/v1/shifts/shift-1",
            Reply(body = """{"status":"CLOSING","z_report":null}"""),
            Reply(body = """{"status":"CLOSED","z_report":{"id":"z-1"}}"""),
        )
        server.on("GET /api/v1/reports/z-1/png", Reply(body = "PNG"))

        val result = checkbox.closeShift(options)

        assertThat(result.success).isTrue()
        assertThat(result.fileId).isEqualTo("z-1.png")
        assertThat(File(tempDir.root, "z-1.png").readText()).isEqualTo("PNG")
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `failed close keeps the shift`() = runBlocking<Unit> {
        openSession()
        server.on(CLOSE_SHIFT, HTML_502)
        server.on("GET /api/v1/shifts/shift-1", Reply(body = OPENED_SHIFT))

        val result = checkbox.closeShift(options)

        assertThat(result.success).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    @Test
    fun `close repeated after a lost response finds the shift closed`() = runBlocking<Unit> {
        openSession()
        server.on(CLOSE_SHIFT, Reply(400, """{"message":"Немає відкритої зміни"}"""))
        server.on("GET /api/v1/shifts/shift-1", Reply(body = """{"status":"CLOSED","z_report":{"id":"z-1"}}"""))
        server.on("GET /api/v1/reports/z-1/png", Reply(body = "PNG"))

        val result = checkbox.closeShift(options)

        assertThat(result.success).isTrue()
        assertThat(checkbox.currentState().shiftOpened).isFalse()
    }

    @Test
    fun `close stuck in progress keeps the shift so it can be checked later`() = runBlocking<Unit> {
        openSession()
        server.on(CLOSE_SHIFT, Reply(202, """{"status":"CLOSING"}"""))
        server.on("GET /api/v1/shifts/shift-1", Reply(body = """{"status":"CLOSING"}"""))

        val result = withTimeout(WAIT_MS) { checkbox.closeShift(options) }

        assertThat(result.success).isFalse()
        assertThat(checkbox.currentState().shiftOpened).isTrue()
    }

    // --- Files ---

    @Test
    fun `receipt download cut short leaves no file behind`() = runBlocking<Unit> {
        openSession()
        server.on(
            "GET /api/v1/receipts/$ORDER/png",
            Reply(raw = "HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\nPNG"),
        )

        val result: OperationResult = checkbox.getReceipt(options)

        assertThat(result.success).isFalse()
        assertThat(File(tempDir.root, "$ORDER.png").exists()).isFalse()
    }

    @Test
    fun `completed receipt download is saved under its final name`() = runBlocking<Unit> {
        openSession()
        server.on("GET /api/v1/receipts/$ORDER/png", Reply(body = "PNG"))

        val result = checkbox.getReceipt(options)

        assertThat(result.fileId).isEqualTo("$ORDER.png")
        assertThat(File(tempDir.root, "$ORDER.png").readText()).isEqualTo("PNG")
        assertThat(tempDir.root.list()!!.toList()).containsExactly("$ORDER.png")
    }

    // --- Shift time ---

    @Test
    fun `shift time is shown in the device time zone`() {
        val kyiv = TimeZone.getTimeZone("Europe/Kyiv")

        assertThat(toLocalDateTime("2026-11-02T16:18:05.811674+00:00", kyiv)).isEqualTo("2026-11-02 18:18:05")
        assertThat(toLocalDateTime("2026-11-02T16:18:05.000Z", kyiv)).isEqualTo("2026-11-02 18:18:05")
        assertThat(toLocalDateTime("2026-11-02T18:18:05+02:00", kyiv)).isEqualTo("2026-11-02 18:18:05")
    }

    @Test
    fun `summer time follows the zone rules`() {
        val kyiv = TimeZone.getTimeZone("Europe/Kyiv")

        assertThat(toLocalDateTime("2026-07-01T12:00:00+00:00", kyiv)).isEqualTo("2026-07-01 15:00:00")
    }

    @Test
    fun `missing or unreadable time does not break the screen`() {
        assertThat(toLocalDateTime("null")).isEmpty()
        assertThat(toLocalDateTime("")).isEmpty()
        assertThat(toLocalDateTime("2026-11-02T16:18:05 somehow")).isEqualTo("2026-11-02 16:18:05")
    }

    private data class Reply(
        val code: Int = 200,
        val body: String = "{}",
        val raw: String? = null,
        val drop: Boolean = false,
    )

    /**
     * Answers by the longest matching "METHOD /path" prefix. Replies play in order and
     * the last one repeats. Anything unscripted gets a 500.
     */
    private class ScriptedServer : Closeable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val script = mutableMapOf<String, ArrayDeque<Reply>>()

        val port: Int = socket.localPort
        val requests = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<Pair<String, String>>()

        fun on(request: String, vararg replies: Reply) {
            synchronized(script) { script[request] = ArrayDeque(replies.toList()) }
        }

        private fun next(request: String): Reply = synchronized(script) {
            val key = script.keys.filter { request.startsWith(it) }.maxByOrNull { it.length }
                ?: return Reply(500, "unscripted")
            val queue = script.getValue(key)
            if (queue.size > 1) queue.removeFirst() else queue.first()
        }

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    try {
                        socket.accept().use { client ->
                            val input = DataInputStream(client.getInputStream())
                            val head = generateSequence { readLine(input) }.takeWhile { it.isNotEmpty() }.toList()
                            val length = head.drop(1)
                                .firstOrNull { it.lowercase().startsWith("content-length:") }
                                ?.substringAfter(':')?.trim()?.toInt() ?: 0
                            val body = ByteArray(length)
                            input.readFully(body)

                            val parts = head.first().split(' ')
                            val request = "${parts[0]} ${parts[1].substringBefore('?')}"
                            requests.add(request)
                            bodies.add(request to body.toString(Charsets.UTF_8))

                            val reply = next(request)
                            if (!reply.drop) {
                                val payload = reply.body.toByteArray()
                                val text = reply.raw?.toByteArray()
                                    ?: ("HTTP/1.1 ${reply.code} X\r\nContent-Length: ${payload.size}\r\n" +
                                        "Connection: close\r\n\r\n").toByteArray() + payload
                                client.getOutputStream().write(text)
                            }
                        }
                    } catch (_: java.io.IOException) {
                        // Closed by close() or the client went away.
                    }
                }
            }
        }

        private fun readLine(input: DataInputStream): String {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) return line.toString().trimEnd('\r')
                line.append(c.toChar())
            }
        }

        override fun close() = socket.close()
    }

    private companion object {
        const val ORDER = "11111111-2222-3333-4444-555555555555"
        const val WAIT_MS = 10_000L

        const val SIGN_IN = "POST /api/v1/cashier/signinPinCode"
        const val SIGN_OUT = "POST /api/v1/cashier/signout"
        const val STATUS = "GET /api/v1/cash-registers/info"
        const val CASHIER_SHIFT = "GET /api/v1/cashier/shift"
        const val CLOSE_SHIFT = "POST /api/v1/shifts/close"
        const val POST_RECEIPT = "POST /api/v1/receipts/sell"
        const val POST_SERVICE = "POST /api/v1/receipts/service"
        const val GET_RECEIPT = "GET /api/v1/receipts/$ORDER"

        const val OPENED_SHIFT = """{"id":"shift-1","status":"OPENED","opened_at":"2026-11-02T08:00:00.000Z"}"""

        val NOT_FOUND = Reply(404, """{"message":"Чек не знайдено"}""")
        val CREATED = Reply(body = """{"status":"CREATED"}""")
        val DONE = Reply(body = """{"status":"DONE"}""")
        val DROP = Reply(drop = true)
        val HTML_502 = Reply(502, "<html><body>Bad Gateway</body></html>")
    }
}
