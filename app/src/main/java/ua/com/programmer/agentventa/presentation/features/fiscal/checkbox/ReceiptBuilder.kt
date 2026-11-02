package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import ua.com.programmer.agentventa.data.local.entity.LOrderContent
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.extensions.calculateLineSum
import ua.com.programmer.agentventa.extensions.roundToInt

private const val DISCOUNT = "DISCOUNT"
private const val EXTRA_CHARGE = "EXTRA_CHARGE"
private const val MODE_VALUE = "VALUE"

/**
 * Builds the receipt for an order so that its lines add up to exactly what the customer
 * pays, the order total.
 *
 * Each line's adjustment is the gap between its full price and its stored sum, not
 * [LOrderContent.discount]: the sum is what the order total is made of, and some paths
 * (copying products from a previous order) reset it without touching the discount.
 *
 * Stored sums keep the unrounded discount, while the fiscal server works per line in
 * kopecks. Rounding the lines separately can therefore miss the total by a few kopecks,
 * and that difference goes onto the last adjusted line. A line with no adjustment is never
 * changed, so an order without discounts is sent as it always was.
 */
internal fun buildReceipt(order: Order, content: List<LOrderContent>): Receipt {
    val fullSums = content.map { calculateLineSum(it.price, it.quantity).roundToInt(100) }
    val sums = content.map { it.sum.roundToInt(100) }.toMutableList()
    val total = order.price.roundToInt(100)

    val lastAdjusted = sums.indices.lastOrNull { sums[it] != fullSums[it] }
    if (lastAdjusted != null) {
        sums[lastAdjusted] += total - sums.sum()
    }

    return Receipt(
        id = order.guid,
        goods = content.mapIndexed { index, line ->
            ReceiptLine(
                good = Good(
                    code = line.code,
                    name = line.description,
                    price = line.price.roundToInt(100),
                ),
                quantity = line.quantity.roundToInt(1000),
                isReturn = order.isReturn == 1,
                discounts = lineDiscounts(sums[index] - fullSums[index]),
            )
        },
        payments = listOf(
            Payment(
                type = if (order.paymentType.contains("CASH")) "CASH" else "CASHLESS",
                value = total,
            ),
        ),
    )
}

private fun lineDiscounts(adjustment: Int): List<ReceiptDiscount>? = when {
    adjustment < 0 -> listOf(ReceiptDiscount(DISCOUNT, MODE_VALUE, -adjustment))
    adjustment > 0 -> listOf(ReceiptDiscount(EXTRA_CHARGE, MODE_VALUE, adjustment))
    else -> null
}
