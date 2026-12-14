package ua.com.programmer.agentventa.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import ua.com.programmer.agentventa.utility.XMap

/**
 * One sale of a product to a client (`client_goods_item`). [date] is the sale document's
 * date-time in UTC milliseconds; rows with the same client, product and date are one sale,
 * so a re-delivered batch overwrites instead of duplicating.
 */
@Entity(tableName = "client_sales", primaryKeys = ["db_guid", "client_guid", "item_guid", "date"])
data class ClientSale(
    @ColumnInfo(name = "db_guid") val databaseId: String = "",
    @ColumnInfo(name = "client_guid") val clientGuid: String = "",
    @ColumnInfo(name = "item_guid") val itemGuid: String = "",
    val date: Long = 0,
    val quantity: Double = 0.0,
    val timestamp: Long = 0,
) {
    companion object Builder {
        fun build(data: XMap): ClientSale {
            return ClientSale(
                databaseId = data.getDatabaseId(),
                clientGuid = data.getString("client_guid"),
                itemGuid = data.getString("item_guid"),
                date = data.getLong("date"),
                quantity = data.getDouble("quantity"),
                timestamp = data.getTimestamp(),
            )
        }
    }
}

fun ClientSale.isValid(): Boolean {
    return databaseId.isNotEmpty()
            && clientGuid.isNotEmpty()
            && itemGuid.isNotEmpty()
            && date > 0
}
