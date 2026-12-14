package ua.com.programmer.agentventa.data.local.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.data.local.entity.OrderFiscalState
import java.io.File

/**
 * Builds a version 32 database from its exported schema and opens it through Room, which
 * runs the migration and validates the result against the entities. Uses its own file and
 * instance: [AppDatabase.getDatabase] is a singleton shared with other test classes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class Migration32To33Test {

    @Test
    fun `orders survive with no fiscal state`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val schema = JsonParser.parseString(
            File("schemas/${AppDatabase::class.java.name}/32.json").readText()
        ).asJsonObject.getAsJsonObject("database")

        val file = context.getDatabasePath(DB_NAME)
        file.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            schema.getAsJsonArray("entities").forEach { entity ->
                val table = entity.asJsonObject
                val name = table.get("tableName").asString
                db.execSQL(table.get("createSql").asString.replace("\${TABLE_NAME}", name))
                table.getAsJsonArray("indices")?.forEach { index ->
                    db.execSQL(index.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", name))
                }
            }
            schema.getAsJsonArray("setupQueries").forEach { db.execSQL(it.asString) }
            db.insert("orders", null, ContentValues().apply {
                put("db_guid", "account")
                put("date", "2026-11-02")
                put("time", 1L)
                put("time_saved", 0L)
                put("number", 7)
                put("guid", "order-1")
                put("company_guid", "")
                put("company", "")
                put("store_guid", "")
                put("store", "")
                put("delivery_date", "")
                put("notes", "")
                put("discount", 0.0)
                put("price_type", "")
                put("payment_type", "CASH")
                put("is_fiscal", 1)
                put("status", "")
                put("price", 100.0)
                put("quantity", 1.0)
                put("weight", 0.0)
                put("discount_value", 0.0)
                put("next_payment", 0.0)
                put("latitude", 0.0)
                put("longitude", 0.0)
                put("distance", 0.0)
                put("location_time", 0L)
                put("rest_type", "")
                put("is_return", 0)
                put("is_delivery", 0)
                put("is_processed", 0)
                put("is_sent", 0)
            })
            db.version = 32
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(AppDatabase.MIGRATION_32_33, AppDatabase.MIGRATION_33_34, AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36)
            .build()
        val order = database.orderDao().getOrder("order-1")

        assertThat(order).isNotNull()
        assertThat(order!!.number).isEqualTo(7)
        assertThat(order.fiscalState).isEqualTo(OrderFiscalState.NONE)

        database.orderDao().setFiscalState("order-1", OrderFiscalState.PENDING)
        assertThat(database.orderDao().getOrder("order-1")!!.fiscalState).isEqualTo(OrderFiscalState.PENDING)

        // The registered state and the processed flag move together, and only once.
        database.orderDao().markFiscalRegistered("order-1", OrderFiscalState.REGISTERED, 100L)
        val registered = database.orderDao().getOrder("order-1")!!
        assertThat(registered.fiscalState).isEqualTo(OrderFiscalState.REGISTERED)
        assertThat(registered.isProcessed).isEqualTo(1)
        assertThat(registered.timeSaved).isEqualTo(100L)
        assertThat(database.orderDao().markFiscalRegistered("order-1", OrderFiscalState.REGISTERED, 200L)).isEqualTo(0)
        database.close()
    }

    private companion object {
        const val DB_NAME = "migration_32_33_test"
    }
}
