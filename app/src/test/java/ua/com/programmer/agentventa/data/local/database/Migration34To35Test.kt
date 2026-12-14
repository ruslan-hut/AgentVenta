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
import java.io.File

/**
 * Builds a version 34 database from its exported schema and opens it through Room, which
 * runs the migration and validates the new client columns against the entity.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class Migration34To35Test {

    @Test
    fun `clients survive with debt control off`() = runBlocking<Unit> {
        val context = RuntimeEnvironment.getApplication()
        val schema = JsonParser.parseString(
            File("schemas/${AppDatabase::class.java.name}/34.json").readText()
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
            db.insert("clients", null, ContentValues().apply {
                put("db_guid", "account")
                put("guid", "c1")
                put("timestamp", 0L)
                put("code1", "")
                put("code2", "")
                put("description", "Shop")
                put("description_lc", "shop")
                put("notes", "")
                put("phone", "")
                put("address", "")
                put("discount", 0.0)
                put("bonus", 0.0)
                put("price_type", "")
                put("is_banned", 0)
                put("ban_message", "")
                put("group_guid", "")
                put("is_active", 1)
                put("is_group", 0)
            })
            db.version = 34
        }

        val database = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(AppDatabase.MIGRATION_34_35, AppDatabase.MIGRATION_35_36)
            .build()
        val client = database.clientDao().getClient("account", "c1").first()

        assertThat(client).isNotNull()
        assertThat(client!!.description).isEqualTo("Shop")
        assertThat(client.debtControl).isEqualTo(0)
        assertThat(client.debtDays).isEqualTo(0)
        assertThat(client.debtOverdue).isEqualTo(0)

        database.dataExchangeDao().upsertClientList(listOf(client.copy(debtControl = 1, debtDays = 5, debtOverdue = 1)))
        val updated = database.clientDao().getClient("account", "c1").first()!!
        assertThat(updated.debtDays).isEqualTo(5)
        assertThat(updated.debtOverdue).isEqualTo(1)
        database.close()
    }

    private companion object {
        const val DB_NAME = "migration_34_35_test"
    }
}
