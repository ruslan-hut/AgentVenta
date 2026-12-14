package ua.com.programmer.agentventa.data.local.database

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.data.local.entity.ClientSale
import java.io.File

/**
 * Builds a version 33 database from its exported schema and opens it through Room, which
 * runs the migration and validates the new client_sales table against the entity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class Migration33To34Test {

    @Test
    fun `client sales table is added and products survive`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val schema = JsonParser.parseString(
            File("schemas/${AppDatabase::class.java.name}/33.json").readText()
        ).asJsonObject.getAsJsonObject("database")

        val file = context.getDatabasePath(DB_NAME)
        file.parentFile!!.mkdirs()
        file.delete()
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
            db.insert("products", null, ContentValues().apply {
                put("db_guid", "account")
                put("guid", "p1")
                put("timestamp", 0L)
                put("code1", "")
                put("code2", "")
                put("vendor_code", "")
                put("vendor_status", "")
                put("status", "")
                put("barcode", "")
                put("sorting", 0L)
                put("description", "Bread")
                put("description_lc", "bread")
                put("price", 0.0)
                put("min_price", 0.0)
                put("base_price", 0.0)
                put("quantity", 0.0)
                put("package_only", 0)
                put("package_value", 0.0)
                put("weight", 0.0)
                put("unit", "")
                put("rest_type", "")
                put("indivisible", 0)
                put("group_guid", "")
                put("is_active", 1)
                put("is_group", 0)
            })
            db.version = 33
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(AppDatabase.MIGRATION_33_34, AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36)
            .build()

        assertThat(database.productDao().getProduct("account", "p1").first()?.description).isEqualTo("Bread")

        database.dataExchangeDao().upsertClientSales(listOf(ClientSale("account", "c1", "p1", "d1", 100, 2.0, 1)))
        val sales = database.productDao().getClientSales("account", "c1", 0).first()
        assertThat(sales).containsExactly(ClientSale("account", "c1", "p1", "d1", 100, 2.0, 1))
        database.close()
    }

    private companion object {
        const val DB_NAME = "migration_33_34_test"
    }
}
