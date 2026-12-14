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
 * Builds a version 35 database from its exported schema and opens it through Room, which
 * runs the migration and validates client_sales, now keyed by document, against the entity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class Migration35To36Test {

    @Test
    fun `client sales are rebuilt with the document key`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val schema = JsonParser.parseString(
            File("schemas/${AppDatabase::class.java.name}/35.json").readText()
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
            db.insert("client_sales", null, ContentValues().apply {
                put("db_guid", "account")
                put("client_guid", "c1")
                put("item_guid", "p1")
                put("date", 100L)
                put("quantity", 2.0)
                put("timestamp", 1L)
            })
            db.version = 35
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(AppDatabase.MIGRATION_35_36)
            .build()

        val dao = database.productDao()
        assertThat(dao.getClientSales("account", "c1", 0).first()).isEmpty()

        database.dataExchangeDao().upsertClientSales(listOf(
            ClientSale("account", "c1", "p1", "d2", 100, 4.0, 1),
            ClientSale("account", "c1", "p1", "d1", 100, 2.0, 1),
        ))
        assertThat(dao.getClientSales("account", "c1", 0).first().map { it.quantity })
            .containsExactly(2.0, 4.0).inOrder()
        database.close()
    }

    private companion object {
        const val DB_NAME = "migration_35_36_test"
    }
}
