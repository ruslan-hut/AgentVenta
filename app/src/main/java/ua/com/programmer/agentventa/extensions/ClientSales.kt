package ua.com.programmer.agentventa.extensions

import ua.com.programmer.agentventa.data.local.entity.ClientSale
import java.math.BigDecimal
import java.math.RoundingMode

/** Days of client sales shown when the server option `clientSalesDays` is missing. */
const val CLIENT_SALES_DAYS_DEFAULT = 30
private const val DAY_MS = 24L * 60 * 60 * 1000
private const val SALES_DELIMITER = " · "

/** Start of the client sales window: [days] before [now], UTC ms. */
fun clientSalesWindowStart(now: Long, days: Int): Long = now - days * DAY_MS

/** A sale quantity without trailing zeros: 2, 1.5, 0.125. */
fun formatSaleQuantity(quantity: Double): String {
    return BigDecimal.valueOf(quantity)
        .setScale(3, RoundingMode.HALF_UP)
        .stripTrailingZeros()
        .toPlainString()
}

/** Product guid → quantities of its sales, oldest first (same date: by document), joined with " · ". */
fun List<ClientSale>.salesByProduct(): Map<String, String> {
    return groupBy { it.itemGuid }.mapValues { (_, sales) ->
        sales.sortedWith(compareBy({ it.date }, { it.documentGuid })).joinToString(SALES_DELIMITER) { formatSaleQuantity(it.quantity) }
    }
}
