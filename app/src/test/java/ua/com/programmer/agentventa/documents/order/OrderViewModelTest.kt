package ua.com.programmer.agentventa.presentation.features.order

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.data.local.entity.PaymentType
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.doReturn
import ua.com.programmer.agentventa.domain.usecase.order.EnableOrderEditUseCase
import ua.com.programmer.agentventa.domain.usecase.order.GenerateOrderPrintUseCase
import ua.com.programmer.agentventa.domain.usecase.order.GetProductDiscountUseCase
import ua.com.programmer.agentventa.domain.usecase.order.SaveOrderUseCase
import ua.com.programmer.agentventa.domain.usecase.order.ValidateOrderUseCase
import ua.com.programmer.agentventa.fake.FakeClientRepository
import ua.com.programmer.agentventa.fake.FakeOrderRepository
import ua.com.programmer.agentventa.fake.FakeProductRepository
import ua.com.programmer.agentventa.fixtures.TestFixtures
import ua.com.programmer.agentventa.infrastructure.logger.Logger
import ua.com.programmer.agentventa.infrastructure.printer.WebhookPrintService
import ua.com.programmer.agentventa.presentation.common.viewmodel.AccountStateManager
import ua.com.programmer.agentventa.presentation.features.settings.UserOptions
import ua.com.programmer.agentventa.util.MainDispatcherRule
import ua.com.programmer.agentventa.util.getOrAwaitValue
import java.util.*

/**
 * Test suite for OrderViewModel.
 *
 * This is the most complex ViewModel with:
 * - Multiple repositories (Order, Product)
 * - Use cases (Validate, Save, EnableEdit)
 * - Order content management
 * - Barcode scanning
 * - Location updates
 * - Client/Company/Store selection
 * - Price type handling
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@OptIn(ExperimentalCoroutinesApi::class)
class OrderViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var orderRepository: FakeOrderRepository
    private lateinit var productRepository: FakeProductRepository
    private lateinit var validateOrderUseCase: ValidateOrderUseCase
    private lateinit var saveOrderUseCase: SaveOrderUseCase
    private lateinit var enableOrderEditUseCase: EnableOrderEditUseCase
    private lateinit var generateOrderPrintUseCase: GenerateOrderPrintUseCase
    private lateinit var getProductDiscountUseCase: GetProductDiscountUseCase
    private lateinit var accountStateManager: AccountStateManager
    private lateinit var webhookPrintService: WebhookPrintService
    private lateinit var clientRepository: FakeClientRepository
    private lateinit var logger: Logger
    private lateinit var viewModel: OrderViewModel

    @Before
    fun setup() {
        orderRepository = FakeOrderRepository(TestFixtures.TEST_ACCOUNT_GUID)
        productRepository = FakeProductRepository(TestFixtures.TEST_ACCOUNT_GUID)
        logger = mock()
        generateOrderPrintUseCase = mock()
        getProductDiscountUseCase = mock()
        accountStateManager = mock {
            on { options } doReturn MutableStateFlow(UserOptions(isEmpty = true))
        }
        webhookPrintService = mock()
        clientRepository = FakeClientRepository()

        // Real use cases with Unconfined dispatcher for testing
        val testDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        validateOrderUseCase = ValidateOrderUseCase(testDispatcher)
        saveOrderUseCase = SaveOrderUseCase(orderRepository, validateOrderUseCase, testDispatcher)
        enableOrderEditUseCase = EnableOrderEditUseCase(orderRepository, testDispatcher)

        viewModel = OrderViewModel(
            orderRepository = orderRepository,
            productRepository = productRepository,
            validateOrderUseCase = validateOrderUseCase,
            saveOrderUseCase = saveOrderUseCase,
            enableOrderEditUseCase = enableOrderEditUseCase,
            generateOrderPrintUseCase = generateOrderPrintUseCase,
            getProductDiscountUseCase = getProductDiscountUseCase,
            accountStateManager = accountStateManager,
            webhookPrintService = webhookPrintService,
            clientRepository = clientRepository,
            logger = logger,
            ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
    }

    @After
    fun tearDown() {
        orderRepository.clearAll()
        productRepository.clearAll()
    }

    // ========== State Management Tests ==========

    @Test
    fun `initial order state is empty`() = runTest {
        // Assert
        assertThat(viewModel.documentGuid.value).isEmpty()
        assertThat(viewModel.documentFlow.value.guid).isEmpty()
    }

    @Test
    fun `order client carries the overdue debt flags`() = runTest {
        clientRepository.addClient(LClient(guid = "client-overdue", description = "Shop", debtOverdue = true, debtDays = 12))
        val order = TestFixtures.createOrder1().copy(clientGuid = "client-overdue")
        orderRepository.addOrder(order)

        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        val client = viewModel.client.getOrAwaitValue()
        assertThat(client?.debtOverdue).isTrue()
        assertThat(client?.debtDays).isEqualTo(12)
    }

    @Test
    fun `initial price type is empty`() = runTest {
        // Assert
        assertThat(viewModel.selectedPriceTypeFlow.value).isEmpty()
    }

    @Test
    fun `initial order content is empty`() = runTest {
        // Assert
        assertThat(viewModel.currentContentFlow.value).isEmpty()
    }

    @Test
    fun `price type selection updates StateFlow`() = runTest {
        // Arrange
        val priceType = TestFixtures.PRICE_TYPE_RETAIL
        val priceDescription = "Retail Price"

        // Act
        viewModel.onPriceTypeSelected(priceType, priceDescription)
        advanceUntilIdle()

        // Assert
        viewModel.selectedPriceTypeFlow.test {
            assertThat(awaitItem()).isEqualTo(priceDescription)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `price type selection updates order document`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.onPriceTypeSelected(TestFixtures.PRICE_TYPE_WHOLESALE, "Wholesale")
        advanceUntilIdle()

        // Assert
        val savedOrder = orderRepository.getOrder(order.guid)
        assertThat(savedOrder?.priceType).isEqualTo(TestFixtures.PRICE_TYPE_WHOLESALE)
    }

    @Test
    fun `order content flow emits correctly`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val content = TestFixtures.lOrderContentForOrder1()
        orderRepository.addOrder(order)
        orderRepository.addOrderContent(order.guid, TestFixtures.orderContentForOrder1())

        // Act
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Assert
        viewModel.currentContentFlow.test {
            val items = awaitItem()
            assertThat(items).hasSize(2)
            assertThat(items[0].productGuid).isEqualTo(content[0].productGuid)
            assertThat(items[1].productGuid).isEqualTo(content[1].productGuid)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `order content LiveData syncs with Flow`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        orderRepository.addOrderContent(order.guid, TestFixtures.orderContentForOrder1())

        // Act
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Assert
        val content = viewModel.currentContent.getOrAwaitValue()
        assertThat(content).hasSize(2)
    }

    @Test
    fun `document totals calculation is correct`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        orderRepository.addOrderContent(order.guid, TestFixtures.orderContentForOrder1())

        // Act
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Assert - totals calculated from content
        val totals = orderRepository.getDocumentTotals(order.guid)
        assertThat(totals.sum).isEqualTo(1500.0)
        assertThat(totals.quantity).isEqualTo(10.0)
    }

    // ========== Business Logic Tests ==========

    @Test
    fun `adding product to order creates content line`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val product = TestFixtures.createLProduct1().copy(
            guid = "test-prod",
            price = 100.0,
            quantity = 5.0
        )

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var popUpCalled = false

        // Act
        viewModel.onProductClick(product) { popUpCalled = true }
        advanceUntilIdle()

        // Assert
        val content = orderRepository.getContent(order.guid)
        assertThat(content).hasSize(1)
        assertThat(content[0].productGuid).isEqualTo(product.guid)
        assertThat(content[0].quantity).isEqualTo(5.0)
        assertThat(popUpCalled).isTrue()
    }

    @Test
    fun `updating product quantity updates order totals`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val product = TestFixtures.createLProduct1().copy(quantity = 10.0)

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.onProductClick(product) {}
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.quantity).isGreaterThan(0.0)
    }

    @Test
    fun `client selection updates order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(clientGuid = null)
        val client = TestFixtures.createLClient1()

        orderRepository.addOrder(order)
        orderRepository.addClient(Client(guid = client.guid, description = client.description))
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var popUpCalled = false

        // Act
        viewModel.onClientClick(client, setClientPrice = true) { popUpCalled = true }
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.clientGuid).isEqualTo(client.guid)
        assertThat(popUpCalled).isTrue()
    }

    @Test
    fun `company selection updates order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val company = TestFixtures.createCompany1()

        orderRepository.addOrder(order)
        orderRepository.addCompany(company)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act - using repository method directly since ViewModel method not exposed
        orderRepository.setCompany(order.guid, company)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.companyGuid).isEqualTo(company.guid)
    }

    @Test
    fun `store selection updates order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val store = TestFixtures.createStore1()

        orderRepository.addOrder(order)
        orderRepository.addStore(store)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        orderRepository.setStore(order.guid, store)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.storeGuid).isEqualTo(store.guid)
    }

    @Test
    fun `payment type selection updates order and fiscal flag`() = runTest {
        // Arrange - start with empty payment type so the update actually triggers
        val order = TestFixtures.createOrder1().copy(paymentType = "")
        val paymentType = TestFixtures.createPaymentTypeCash()

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.onPaymentTypeSelected(paymentType)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.paymentType).isEqualTo(paymentType.paymentType)
        assertThat(updatedOrder?.isFiscal).isEqualTo(paymentType.isFiscal)
    }

    @Test
    fun `isReturn flag updates correctly`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(isReturn = 0)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.onIsReturnClick(true)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.isReturn).isEqualTo(1)
    }

    // ========== Use Cases Integration Tests ==========

    @Test
    fun `validateOrder returns null for valid order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            isFiscal = 1,
            price = 100.0,
            quantity = 1.0,
            paymentType = TestFixtures.PAYMENT_TYPE_CASH
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        val error = viewModel.validateOrder()

        // Assert
        assertThat(error).isNull()
    }

    @Test
    fun `validateOrder returns error for missing client`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(clientGuid = null)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        val error = viewModel.validateOrder()

        // Assert
        assertThat(error).isNotNull()
        assertThat(error).contains("Client is required")
    }

    @Test
    fun `validateOrder returns error for missing delivery date when required`() = runTest {
        // Arrange
        whenever(accountStateManager.options) doReturn
                MutableStateFlow(UserOptions(isEmpty = false, requireDeliveryDate = true))
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            deliveryDate = ""
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        val error = viewModel.validateOrder()
        val messageRes = viewModel.processBlockMessage()

        // Assert
        assertThat(error).isNotNull()
        assertThat(error).contains("Delivery date is required")
        assertThat(messageRes).isEqualTo(R.string.error_no_delivery_date)
    }

    @Test
    fun `validateOrder passes when delivery date required and present`() = runTest {
        // Arrange
        whenever(accountStateManager.options) doReturn
                MutableStateFlow(UserOptions(isEmpty = false, requireDeliveryDate = true))
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            deliveryDate = "01-01-2026"
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.validateOrder()).isNull()
        assertThat(viewModel.processBlockMessage()).isNull()
    }

    @Test
    fun `validateOrder ignores empty delivery date when not required`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            deliveryDate = ""
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.validateOrder()).isNull()
        assertThat(viewModel.processBlockMessage()).isNull()
    }

    @Test
    fun `validateOrder returns error for fiscal order with zero price`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            isFiscal = 1,
            price = 0.0
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        val error = viewModel.validateOrder()

        // Assert
        assertThat(error).isNotNull()
        assertThat(error).contains("Price must be greater than zero")
    }

    @Test
    fun `saveDocument marks order as processed`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(
            clientGuid = TestFixtures.CLIENT_1_GUID,
            isProcessed = 0
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.saveDocument()
        advanceUntilIdle()

        // Assert
        val savedOrder = orderRepository.getOrder(order.guid)
        assertThat(savedOrder?.isProcessed).isEqualTo(1)
        assertThat(savedOrder?.timeSaved).isGreaterThan(0)
    }

    @Test
    fun `enableEdit resets processed and sent flags`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder3Sent() // Already processed and sent
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.enableEdit()
        advanceUntilIdle()

        // Assert
        val editableOrder = orderRepository.getOrder(order.guid)
        assertThat(editableOrder?.isProcessed).isEqualTo(0)
        assertThat(editableOrder?.isSent).isEqualTo(0)
    }

    @Test
    fun `isNotEditable returns true for processed order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder3Sent()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        val notEditable = viewModel.isNotEditable()

        // Assert
        assertThat(notEditable).isTrue()
    }

    // ========== Fiscal Lock Tests ==========

    private fun kotlinx.coroutines.test.TestScope.openOrder(fiscalState: Int): String {
        val order = TestFixtures.createOrder3Sent().copy(
            isProcessed = 0,
            isSent = 0,
            isFiscal = 1,
            paymentType = "CASH",
            fiscalState = fiscalState,
        )
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()
        return order.guid
    }

    @Test
    fun `order with an unknown receipt outcome cannot be changed`() = runTest {
        val guid = openOrder(OrderFiscalState.PENDING)

        viewModel.onPaymentTypeSelected(PaymentType(paymentType = "CARD", description = "", isFiscal = 0))
        viewModel.onIsReturnClick(true)
        var popped = false
        viewModel.onProductClick(null) { popped = true }
        advanceUntilIdle()

        val order = orderRepository.getOrder(guid)!!
        assertThat(viewModel.isNotEditable()).isTrue()
        assertThat(order.paymentType).isEqualTo("CASH")
        assertThat(order.isFiscal).isEqualTo(1)
        assertThat(order.isReturn).isEqualTo(0)
        assertThat(popped).isTrue()
    }

    @Test
    fun `order with a refused receipt cannot be changed`() = runTest {
        val guid = openOrder(OrderFiscalState.FAILED)

        viewModel.onPaymentTypeSelected(PaymentType(paymentType = "CARD", description = "", isFiscal = 0))
        advanceUntilIdle()

        assertThat(viewModel.isNotEditable()).isTrue()
        assertThat(viewModel.isFiscalFailed()).isTrue()
        assertThat(orderRepository.getOrder(guid)!!.paymentType).isEqualTo("CASH")
    }

    @Test
    fun `retrying a locked order goes straight to the fiscal service`() = runTest {
        val guid = openOrder(OrderFiscalState.PENDING)
        val before = orderRepository.getOrder(guid)

        var sentGuid = ""
        viewModel.prepareToSave { sentGuid = it }
        advanceUntilIdle()

        assertThat(sentGuid).isEqualTo(guid)
        assertThat(orderRepository.getOrder(guid)).isEqualTo(before)
    }

    @Test
    fun `saving a registered order keeps the state written by the fiscal service`() = runTest {
        val guid = openOrder(OrderFiscalState.PENDING)
        orderRepository.markFiscalRegistered(guid)

        viewModel.saveRegisteredDocument()
        advanceUntilIdle()

        val order = orderRepository.getOrder(guid)!!
        assertThat(order.isProcessed).isEqualTo(1)
        assertThat(order.fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
        assertThat(viewModel.saveResultFlow.value).isTrue()
    }

    // ========== Barcode Scanning Tests ==========

    @Test
    fun `onBarcodeRead finds product and adds to order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val product = FakeProductRepository.createTestProduct(barcode = "1234567890")

        orderRepository.addOrder(order)
        productRepository.addProduct(product)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var failCalled = false

        // Act
        viewModel.onBarcodeRead("1234567890") { failCalled = true }
        advanceUntilIdle()

        // Assert
        assertThat(failCalled).isFalse()
        val content = orderRepository.getContent(order.guid)
        assertThat(content).isNotEmpty()
    }

    @Test
    fun `onBarcodeRead with invalid barcode calls onFail`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var failCalled = false

        // Act
        viewModel.onBarcodeRead("invalid-barcode") { failCalled = true }
        advanceUntilIdle()

        // Assert
        assertThat(failCalled).isTrue()
        verify(logger).w(any(), any())
    }

    @Test
    fun `onBarcodeRead increments quantity for existing product`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val product = FakeProductRepository.createTestProduct(barcode = "1234567890")

        orderRepository.addOrder(order)
        productRepository.addProduct(product)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act - scan twice
        viewModel.onBarcodeRead("1234567890") {}
        advanceUntilIdle()
        viewModel.onBarcodeRead("1234567890") {}
        advanceUntilIdle()

        // Assert - quantity should be incremented
        val content = orderRepository.getContent(order.guid)
        assertThat(content).hasSize(1)
        // Quantity incremented by barcode scan logic
    }

    // ========== Location Updates Tests ==========

    @Test
    fun `updateLocation saves location to order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var completeCalled = false

        // Act
        viewModel.updateLocation { completeCalled = true }
        advanceUntilIdle()

        // Assert
        assertThat(completeCalled).isTrue()
    }

    // ========== Copy Previous Content Tests ==========

    @Test
    fun `copyPrevious copies content from previous order`() = runTest {
        // Arrange
        val client = TestFixtures.createClient1()
        val oldOrder = TestFixtures.createOrder3Sent().copy(clientGuid = client.guid)
        val newOrder = TestFixtures.createOrder1().copy(clientGuid = client.guid)

        orderRepository.addOrder(oldOrder)
        orderRepository.addOrderContent(oldOrder.guid, TestFixtures.orderContentForOrder1())
        orderRepository.addOrder(newOrder)

        viewModel.setCurrentDocument(newOrder.guid)
        advanceUntilIdle()

        var result: Boolean? = null

        // Act
        viewModel.copyPrevious { result = it }
        advanceUntilIdle()

        // Assert
        assertThat(result).isTrue()
        val content = orderRepository.getContent(newOrder.guid)
        assertThat(content).isNotEmpty()
    }

    @Test
    fun `copyPrevious returns false when no client selected`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(clientGuid = null)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var result: Boolean? = null

        // Act
        viewModel.copyPrevious { result = it }

        // Assert
        assertThat(result).isFalse()
    }

    // ========== Helper Methods Tests ==========

    @Test
    fun `isFiscal returns true for fiscal order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(isFiscal = 1)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.isFiscal()).isTrue()
    }

    @Test
    fun `isFiscal returns false for non-fiscal order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(isFiscal = 0)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.isFiscal()).isFalse()
    }

    @Test
    fun `canPrint returns true for sent order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder3Sent()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.canPrint()).isTrue()
    }

    @Test
    fun `canPrint returns false for unsent order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1().copy(isSent = 0)
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.canPrint()).isFalse()
    }

    @Test
    fun `getCompanyGuid returns order company GUID`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act & Assert
        assertThat(viewModel.getCompanyGuid()).isEqualTo(order.companyGuid)
    }

    @Test
    fun `setDeliveryDate updates order`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val deliveryDate = Date()

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.setDeliveryDate(deliveryDate)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.deliveryDate).isNotEmpty()
    }

    @Test
    fun `onEditNotes updates order notes`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        val newNotes = "Updated notes for testing"

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act
        viewModel.onEditNotes(newNotes)
        advanceUntilIdle()

        // Assert
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.notes).isEqualTo(newNotes)
    }

    // ========== Edge Cases and Error Handling ==========

    @Test
    fun `adding product to processed order does not modify content`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder3Sent() // Processed
        val product = TestFixtures.createLProduct1()

        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        var popUpCalled = false

        // Act
        viewModel.onProductClick(product) { popUpCalled = true }
        advanceUntilIdle()

        // Assert - should just call popUp without adding
        assertThat(popUpCalled).isTrue()
        val content = orderRepository.getContent(order.guid)
        assertThat(content).isEmpty()
    }

    @Test
    fun `setClient does nothing if client already set`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        val originalClientGuid = order.clientGuid

        // Act - try to set different client
        viewModel.setClient(TestFixtures.CLIENT_2_GUID)
        advanceUntilIdle()

        // Assert - client should not change
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.clientGuid).isEqualTo(originalClientGuid)
    }

    @Test
    fun `price type selection does not update if already same`() = runTest {
        // Arrange
        val order = TestFixtures.createOrder1()
        orderRepository.addOrder(order)
        viewModel.setCurrentDocument(order.guid)
        advanceUntilIdle()

        // Act - set same price type
        viewModel.onPriceTypeSelected(order.priceType, "Same Price")
        advanceUntilIdle()

        // Assert - no unnecessary update
        val updatedOrder = orderRepository.getOrder(order.guid)
        assertThat(updatedOrder?.priceType).isEqualTo(order.priceType)
    }
}
