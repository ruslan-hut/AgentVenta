package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import org.junit.Test
import ua.com.programmer.agentventa.data.local.entity.LOrderContent
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.extensions.PriceCalculator
import ua.com.programmer.agentventa.extensions.calculateLineSum
import ua.com.programmer.agentventa.extensions.round
import ua.com.programmer.agentventa.extensions.roundToInt
import kotlin.random.Random

class ReceiptBuilderTest {

    private fun line(price: Double, quantity: Double, discountPercent: Double = 0.0): LOrderContent {
        val result = PriceCalculator.calculateLineWithDiscount(price, quantity, discountPercent)
        return LOrderContent(
            orderGuid = "order",
            productGuid = "p",
            code = "c",
            description = "d",
            unit = "",
            quantity = quantity,
            price = price,
            sum = result.sum,
            discount = result.discount,
            weight = 0.0,
        )
    }

    // The total the way OrderViewModel.prepareToSave computes it.
    private fun orderOf(lines: List<LOrderContent>, paymentType: String = "CASH", isReturn: Int = 0) = Order(
        guid = "order",
        paymentType = paymentType,
        isReturn = isReturn,
        price = lines.sumOf { it.sum }.round(2),
    )

    private fun receiptOf(vararg lines: LOrderContent): Receipt {
        val list = lines.toList()
        return buildReceipt(orderOf(list), list)
    }

    // The line total as the fiscal server arrives at it from what the receipt carries.
    private fun ReceiptLine.total(): Int {
        val full = calculateLineSum(good.price / 100.0, quantity / 1000.0).roundToInt(100)
        return full + discounts.orEmpty().sumOf {
            if (it.type == "EXTRA_CHARGE") it.value else -it.value
        }
    }

    @Test
    fun `line without a discount carries none and stays out of the JSON`() {
        val receipt = receiptOf(line(100.0, 1.0))

        assertThat(receipt.goods.single().discounts).isNull()
        assertThat(Gson().toJson(receipt)).doesNotContain("discounts")
        assertThat(receipt.payments.single().value).isEqualTo(10000)
    }

    @Test
    fun `discount is sent as an amount in kopecks and the payment matches it`() {
        val receipt = receiptOf(line(100.0, 2.0, -10.0))
        val line = receipt.goods.single()

        assertThat(line.good.price).isEqualTo(10000)
        assertThat(line.quantity).isEqualTo(2000)
        assertThat(line.discounts).containsExactly(ReceiptDiscount("DISCOUNT", "VALUE", 2000))
        assertThat(receipt.payments.single().value).isEqualTo(18000)
    }

    @Test
    fun `surcharge is sent as an extra charge`() {
        val receipt = receiptOf(line(100.0, 1.0, 5.0))

        assertThat(receipt.goods.single().discounts).containsExactly(ReceiptDiscount("EXTRA_CHARGE", "VALUE", 500))
        assertThat(receipt.payments.single().value).isEqualTo(10500)
    }

    @Test
    fun `rounding difference goes onto the last discounted line`() {
        // Each line is 9.6665: rounded alone they give 29.01, the order total is 29.00.
        val receipt = receiptOf(
            line(10.0, 1.0, -3.335),
            line(10.0, 1.0, -3.335),
            line(10.0, 1.0, -3.335),
        )

        assertThat(receipt.payments.single().value).isEqualTo(2900)
        assertThat(receipt.goods.sumOf { it.total() }).isEqualTo(2900)
        assertThat(receipt.goods.map { it.discounts!!.single().value }).containsExactly(33, 33, 34).inOrder()
    }

    @Test
    fun `rounding difference leaves lines without a discount alone`() {
        val receipt = receiptOf(
            line(10.0, 1.0, -3.335),
            line(10.0, 1.0, -3.335),
            line(10.0, 1.0, -3.335),
            line(50.0, 1.0),
        )

        assertThat(receipt.goods.last().discounts).isNull()
        assertThat(receipt.goods.sumOf { it.total() }).isEqualTo(receipt.payments.single().value)
    }

    @Test
    fun `stale discount field does not count when the sum says otherwise`() {
        // Copying products from a previous order resets the sum and leaves the discount.
        val copied = line(100.0, 1.0).copy(discount = -5.0)

        assertThat(receiptOf(copied).goods.single().discounts).isNull()
    }

    @Test
    fun `fractional quantity without discounts is sent unchanged`() {
        val receipt = receiptOf(line(0.33, 1.5), line(0.33, 1.5))

        assertThat(receipt.goods.all { it.discounts == null }).isTrue()
    }

    @Test
    fun `return keeps its flag and its discount`() {
        val lines = listOf(line(100.0, 1.0, -10.0))
        val line = buildReceipt(orderOf(lines, isReturn = 1), lines).goods.single()

        assertThat(line.isReturn).isTrue()
        assertThat(line.discounts).containsExactly(ReceiptDiscount("DISCOUNT", "VALUE", 1000))
    }

    @Test
    fun `payment type maps to cash and cashless`() {
        val lines = listOf(line(1.0, 1.0))

        assertThat(buildReceipt(orderOf(lines, "CASH"), lines).payments.single().type).isEqualTo("CASH")
        assertThat(buildReceipt(orderOf(lines, "CARD"), lines).payments.single().type).isEqualTo("CASHLESS")
    }

    @Test
    fun `any discounted order adds up to its total`() {
        val random = Random(20261102)
        repeat(5000) {
            val lines = List(random.nextInt(1, 30)) {
                line(
                    price = random.nextInt(1, 500000) / 100.0,
                    quantity = random.nextInt(1, 50000) / 1000.0,
                    discountPercent = random.nextInt(-5000, 2000) / 100.0,
                )
            }
            val receipt = buildReceipt(orderOf(lines), lines)

            assertThat(receipt.goods.sumOf { it.total() }).isEqualTo(receipt.payments.single().value)
            assertThat(receipt.goods.all { it.total() >= 0 }).isTrue()
        }
    }
}
