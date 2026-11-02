package ua.com.programmer.agentventa.domain.usecase.order

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderContent
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import ua.com.programmer.agentventa.domain.result.Result
import ua.com.programmer.agentventa.fake.FakeOrderRepository

class CopyOrderUseCaseTest {

    private val orders = FakeOrderRepository()
    private val useCase = CopyOrderUseCase(orders)

    private fun source(fiscalState: Int) = Order(
        guid = "source",
        clientGuid = "client-1",
        paymentType = "CASH",
        isFiscal = 1,
        price = 100.0,
        quantity = 2.0,
        isReturn = 1,
        fiscalState = fiscalState,
    ).also {
        orders.addOrder(it)
        orders.addOrderContent(
            "source",
            listOf(OrderContent(orderGuid = "source", productGuid = "p-1", price = 50.0, quantity = 2.0, sum = 100.0))
        )
    }

    private suspend fun copyOf(order: Order) = (useCase(order) as Result.Success).data

    @Test
    fun `copy of a refused order carries the sale under a new id and is editable`() = runBlocking<Unit> {
        val copy = copyOf(source(OrderFiscalState.FAILED))

        assertThat(copy.guid).isNotEqualTo("source")
        assertThat(copy.fiscalState).isEqualTo(OrderFiscalState.NONE)
        assertThat(copy.isProcessed).isEqualTo(0)
        assertThat(copy.isFiscal).isEqualTo(1)
        assertThat(copy.price).isEqualTo(100.0)
        assertThat(copy.isReturn).isEqualTo(1)

        val lines = orders.getContent(copy.guid)
        assertThat(lines).hasSize(1)
        assertThat(lines.single().orderGuid).isEqualTo(copy.guid)
        assertThat(lines.single().quantity).isEqualTo(2.0)
    }

    @Test
    fun `copy of a refused order leaves the source frozen`() = runBlocking<Unit> {
        copyOf(source(OrderFiscalState.FAILED))

        assertThat(orders.getOrder("source")!!.fiscalState).isEqualTo(OrderFiscalState.FAILED)
        assertThat(orders.getContent("source")).hasSize(1)
    }

    @Test
    fun `ordinary copy stays a blank order for the same client`() = runBlocking<Unit> {
        val copy = copyOf(source(OrderFiscalState.NONE))

        assertThat(copy.clientGuid).isEqualTo("client-1")
        assertThat(copy.price).isEqualTo(0.0)
        assertThat(orders.getContent(copy.guid)).isEmpty()
    }
}
