package ua.com.programmer.agentventa.data.local.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import ua.com.programmer.agentventa.data.local.entity.Cash
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.ClientImage
import ua.com.programmer.agentventa.data.local.entity.ClientLocation
import ua.com.programmer.agentventa.data.local.entity.Company
import ua.com.programmer.agentventa.data.local.entity.ClientSale
import ua.com.programmer.agentventa.data.local.entity.DebugLogEntry
import ua.com.programmer.agentventa.data.local.entity.Debt
import ua.com.programmer.agentventa.data.local.entity.Discount
import ua.com.programmer.agentventa.data.local.entity.LocationHistory
import ua.com.programmer.agentventa.data.local.entity.LogEvent
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderContent
import ua.com.programmer.agentventa.data.local.entity.PaymentType
import ua.com.programmer.agentventa.data.local.entity.PriceType
import ua.com.programmer.agentventa.data.local.entity.Product
import ua.com.programmer.agentventa.data.local.entity.ProductImage
import ua.com.programmer.agentventa.data.local.entity.ProductPrice
import ua.com.programmer.agentventa.data.local.entity.Rest
import ua.com.programmer.agentventa.data.local.entity.Store
import ua.com.programmer.agentventa.data.local.entity.Task
import ua.com.programmer.agentventa.data.local.entity.UserAccount
import ua.com.programmer.agentventa.data.local.dao.CashDao
import ua.com.programmer.agentventa.data.local.dao.ClientDao
import ua.com.programmer.agentventa.data.local.dao.CommonDao
import ua.com.programmer.agentventa.data.local.dao.CompanyDao
import ua.com.programmer.agentventa.data.local.dao.DataExchangeDao
import ua.com.programmer.agentventa.data.local.dao.DebugLogDao
import ua.com.programmer.agentventa.data.local.dao.DiscountDao
import ua.com.programmer.agentventa.data.local.dao.LocationDao
import ua.com.programmer.agentventa.data.local.dao.LogDao
import ua.com.programmer.agentventa.data.local.dao.OrderDao
import ua.com.programmer.agentventa.data.local.dao.ProductDao
import ua.com.programmer.agentventa.data.local.dao.RestDao
import ua.com.programmer.agentventa.data.local.dao.StoreDao
import ua.com.programmer.agentventa.data.local.dao.TaskDao
import ua.com.programmer.agentventa.data.local.dao.UserAccountDao

@Database(entities = [
    UserAccount::class,
    Order::class,
    OrderContent::class,
    Product::class,
    ProductPrice::class,
    ProductImage::class,
    PriceType::class,
    PaymentType::class,
    Client::class,
    Debt::class,
    ClientLocation::class,
    ClientImage::class,
    LocationHistory::class,
    Task::class,
    Cash::class,
    LogEvent::class,
    Rest::class,
    Company::class,
    Store::class,
    Discount::class,
    DebugLogEntry::class,
    ClientSale::class,
                     ], version = 36, exportSchema = true)
abstract class AppDatabase: RoomDatabase() {

    abstract fun orderDao(): OrderDao
    abstract fun productDao(): ProductDao
    abstract fun clientDao(): ClientDao
    abstract fun locationDao(): LocationDao
    abstract fun userAccountDao(): UserAccountDao
    abstract fun logDao(): LogDao
    abstract fun dataExchangeDao(): DataExchangeDao
    abstract fun taskDao(): TaskDao
    abstract fun cashDao(): CashDao
    abstract fun commonDao(): CommonDao
    abstract fun companyDao(): CompanyDao
    abstract fun storeDao(): StoreDao
    abstract fun restDao(): RestDao
    abstract fun discountDao(): DiscountDao
    abstract fun debugLogDao(): DebugLogDao

    companion object {

        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE debts ADD COLUMN content TEXT NOT NULL DEFAULT ''")
            }
        }
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE client_locations ADD COLUMN address TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE client_locations ADD COLUMN is_modified INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE client_images (" +
                        "db_guid TEXT NOT NULL DEFAULT ''," +
                        "client_guid TEXT NOT NULL DEFAULT ''," +
                        "guid TEXT NOT NULL DEFAULT ''," +
                        "url TEXT NOT NULL DEFAULT ''," +
                        "description TEXT NOT NULL DEFAULT ''," +
                        "timestamp INTEGER NOT NULL DEFAULT 0," +
                        "is_local INTEGER NOT NULL DEFAULT 0," +
                        "is_sent INTEGER NOT NULL DEFAULT 0," +
                        "is_default INTEGER NOT NULL DEFAULT 0," +
                        "PRIMARY KEY(db_guid,client_guid,guid))")
            }
        }
        private val MIGRATION_16_17 = object : Migration(16, 17) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE payment_types (" +
                        "db_guid TEXT NOT NULL DEFAULT ''," +
                        "payment_type TEXT NOT NULL DEFAULT ''," +
                        "description TEXT NOT NULL DEFAULT ''," +
                        "timestamp INTEGER NOT NULL DEFAULT 0," +
                        "is_fiscal INTEGER NOT NULL DEFAULT 0," +
                        "is_default INTEGER NOT NULL DEFAULT 0," +
                        "PRIMARY KEY(db_guid,payment_type))")
                db.execSQL("ALTER TABLE orders ADD COLUMN is_fiscal INTEGER NOT NULL DEFAULT 0")
            }
        }
        private val MIGRATION_17_18 = object : Migration(17, 18) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE companies (" +
                        "db_guid TEXT NOT NULL DEFAULT ''," +
                        "guid TEXT NOT NULL DEFAULT ''," +
                        "description TEXT NOT NULL DEFAULT ''," +
                        "is_default INTEGER NOT NULL DEFAULT 0," +
                        "timestamp INTEGER NOT NULL DEFAULT 0," +
                        "PRIMARY KEY(db_guid,guid))")

                db.execSQL("CREATE TABLE stores (" +
                        "db_guid TEXT NOT NULL DEFAULT ''," +
                        "guid TEXT NOT NULL DEFAULT ''," +
                        "description TEXT NOT NULL DEFAULT ''," +
                        "is_default INTEGER NOT NULL DEFAULT 0," +
                        "timestamp INTEGER NOT NULL DEFAULT 0," +
                        "PRIMARY KEY(db_guid,guid))")

                db.execSQL("CREATE TABLE rests (" +
                        "db_guid TEXT NOT NULL DEFAULT ''," +
                        "company_guid TEXT NOT NULL DEFAULT ''," +
                        "store_guid TEXT NOT NULL DEFAULT ''," +
                        "product_guid TEXT NOT NULL DEFAULT ''," +
                        "quantity REAL NOT NULL DEFAULT 0.0," +
                        "timestamp INTEGER NOT NULL DEFAULT 0," +
                        "PRIMARY KEY(db_guid,company_guid,store_guid,product_guid))")

                db.execSQL("ALTER TABLE orders ADD COLUMN company_guid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE orders ADD COLUMN company TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE orders ADD COLUMN store_guid TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE orders ADD COLUMN store TEXT NOT NULL DEFAULT ''")

                db.execSQL("ALTER TABLE cash ADD COLUMN company_guid TEXT NOT NULL DEFAULT ''")

                db.execSQL("DROP TABLE debts")
                db.execSQL("CREATE TABLE debts ("+
                    "db_guid TEXT NOT NULL DEFAULT '',"+
                    "company_guid TEXT NOT NULL DEFAULT '',"+
                    "client_guid TEXT NOT NULL DEFAULT '',"+
                    "doc_guid TEXT NOT NULL DEFAULT '',"+
                    "doc_id TEXT NOT NULL DEFAULT '',"+
                    "doc_type TEXT NOT NULL DEFAULT '',"+
                    "has_content INTEGER NOT NULL DEFAULT 0,"+
                    "content TEXT NOT NULL DEFAULT '',"+
                    "sum REAL NOT NULL DEFAULT 0.0,"+
                    "sum_in REAL NOT NULL DEFAULT 0.0,"+
                    "sum_out REAL NOT NULL DEFAULT 0.0,"+
                    "is_total INTEGER NOT NULL DEFAULT 0,"+
                    "sorting INTEGER NOT NULL DEFAULT 0,"+
                    "timestamp INTEGER NOT NULL DEFAULT 0,"+
                    "PRIMARY KEY(db_guid, company_guid, client_guid, doc_id))")
            }
        }
        private val MIGRATION_18_19 = object : Migration(18, 19) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cash ADD COLUMN company TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE cash ADD COLUMN client TEXT NOT NULL DEFAULT ''")
            }
        }
        private val MIGRATION_19_20 = object : Migration(19, 20) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cash ADD COLUMN status TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Add indexes for Order table
                db.execSQL("CREATE INDEX IF NOT EXISTS index_orders_db_guid ON orders(db_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_orders_db_guid_time ON orders(db_guid, time)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_orders_db_guid_client_guid ON orders(db_guid, client_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_orders_db_guid_is_sent ON orders(db_guid, is_sent)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_orders_client_guid_time ON orders(client_guid, time)")

                // Add indexes for Client table
                db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_db_guid ON clients(db_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_db_guid_group_guid ON clients(db_guid, group_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_db_guid_is_group ON clients(db_guid, is_group)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_clients_db_guid_description_lc ON clients(db_guid, description_lc)")

                // Add indexes for Product table
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_db_guid ON products(db_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_db_guid_group_guid ON products(db_guid, group_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_db_guid_is_group ON products(db_guid, is_group)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_db_guid_barcode ON products(db_guid, barcode)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_products_db_guid_description_lc ON products(db_guid, description_lc)")

                // Add indexes for OrderContent table
                db.execSQL("CREATE INDEX IF NOT EXISTS index_order_content_order_guid ON order_content(order_guid)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_order_content_order_guid_product_guid ON order_content(order_guid, product_guid)")
            }
        }

        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Add relay_server field to user_accounts table for WebSocket support
                db.execSQL("ALTER TABLE user_accounts ADD COLUMN relay_server TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_accounts ADD COLUMN sync_email TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE user_accounts ADD COLUMN use_websocket INTEGER NOT NULL DEFAULT 1")
            }
        }

        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Remove sync_email column by recreating user_accounts table
                db.execSQL("CREATE TABLE user_accounts_new (" +
                        "guid TEXT NOT NULL, " +
                        "is_current INTEGER NOT NULL DEFAULT 0, " +
                        "extended_id INTEGER NOT NULL DEFAULT 0, " +
                        "description TEXT NOT NULL DEFAULT '', " +
                        "license TEXT NOT NULL DEFAULT '', " +
                        "data_format TEXT NOT NULL DEFAULT '', " +
                        "db_server TEXT NOT NULL DEFAULT '', " +
                        "db_name TEXT NOT NULL DEFAULT '', " +
                        "db_user TEXT NOT NULL DEFAULT '', " +
                        "db_password TEXT NOT NULL DEFAULT '', " +
                        "token TEXT NOT NULL DEFAULT '', " +
                        "options TEXT NOT NULL DEFAULT '', " +
                        "relay_server TEXT NOT NULL DEFAULT '', " +
                        "use_websocket INTEGER NOT NULL DEFAULT 1, " +
                        "PRIMARY KEY(guid))")
                db.execSQL("INSERT INTO user_accounts_new " +
                        "(guid, is_current, extended_id, description, license, data_format, " +
                        "db_server, db_name, db_user, db_password, token, options, relay_server, use_websocket) " +
                        "SELECT guid, is_current, extended_id, description, license, data_format, " +
                        "db_server, db_name, db_user, db_password, token, options, relay_server, use_websocket " +
                        "FROM user_accounts")
                db.execSQL("DROP TABLE user_accounts")
                db.execSQL("ALTER TABLE user_accounts_new RENAME TO user_accounts")
            }
        }

        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE discounts (" +
                        "db_guid TEXT NOT NULL DEFAULT '', " +
                        "client_guid TEXT NOT NULL DEFAULT '', " +
                        "product_guid TEXT NOT NULL DEFAULT '', " +
                        "discount REAL NOT NULL DEFAULT 0.0, " +
                        "timestamp INTEGER NOT NULL DEFAULT 0, " +
                        "PRIMARY KEY(db_guid, client_guid, product_guid))")
            }
        }

        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE debug_log_entries (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "timestamp INTEGER NOT NULL, " +
                        "level TEXT NOT NULL, " +
                        "tag TEXT NOT NULL, " +
                        "message TEXT NOT NULL, " +
                        "fields TEXT NOT NULL DEFAULT '{}', " +
                        "sent INTEGER NOT NULL DEFAULT 0, " +
                        "attempts INTEGER NOT NULL DEFAULT 0)"
                )
                db.execSQL("CREATE INDEX index_debug_log_entries_sent ON debug_log_entries(sent)")
                db.execSQL("CREATE INDEX index_debug_log_entries_timestamp ON debug_log_entries(timestamp)")
            }
        }

        // Phase 5 rollout: migrate every WebSocket-relay account to REST relay.
        // Data-only migration (no schema change). Legacy direct-1C HTTP accounts
        // (data_format='HTTP_service') and the demo account are left untouched;
        // an account can still be switched back to WebSocket from settings.
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE user_accounts SET data_format = 'REST_relay' " +
                        "WHERE data_format = 'WebSocket_relay'"
                )
            }
        }

        // WebSocket transport removed. Normalize every remaining non-direct-1C
        // account to REST relay so it routes through /api/v1/device after update.
        // Catches residual 'WebSocket_relay', empty, and legacy FTP/Web values
        // that MIGRATION_27_28 missed. HTTP_service (direct 1C, incl. the demo
        // account) is the only transport left untouched.
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "UPDATE user_accounts SET data_format = 'REST_relay' " +
                        "WHERE data_format <> 'HTTP_service'"
                )
            }
        }

        // Debt list grouping: the data source may split a client's documents into
        // named groups and send the total of each group with every row of it.
        // Both columns stay empty for sources that do not group - the list then
        // renders flat, exactly as before.
        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE debts ADD COLUMN group_name TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE debts ADD COLUMN group_sum REAL NOT NULL DEFAULT 0.0")
            }
        }

        // Parent-document link on cash: reference_guid (already present) carries the
        // ERP UUID uploaded for identification; reference stores the debt's doc_id as
        // human-readable presentation shown in the form. Empty for legacy rows.
        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cash ADD COLUMN reference TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN is_delivery INTEGER NOT NULL DEFAULT 0")
            }
        }

        internal val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE orders ADD COLUMN fiscal_state INTEGER NOT NULL DEFAULT 0")
            }
        }

        // Sales of products to clients (client_goods_item), shown in the order product picker.
        internal val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `client_sales` (`db_guid` TEXT NOT NULL, `client_guid` TEXT NOT NULL, `item_guid` TEXT NOT NULL, `date` INTEGER NOT NULL, `quantity` REAL NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`db_guid`, `client_guid`, `item_guid`, `date`))")
            }
        }

        // Client debt control flags computed by 1C (debt_control, debt_days, debt_overdue).
        internal val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE clients ADD COLUMN debt_control INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE clients ADD COLUMN debt_days INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE clients ADD COLUMN debt_overdue INTEGER NOT NULL DEFAULT 0")
            }
        }

        // client_sales is a cache refilled by every sync, so the key change drops the rows.
        internal val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DROP TABLE IF EXISTS `client_sales`")
                db.execSQL("CREATE TABLE IF NOT EXISTS `client_sales` (`db_guid` TEXT NOT NULL, `client_guid` TEXT NOT NULL, `item_guid` TEXT NOT NULL, `doc_guid` TEXT NOT NULL, `date` INTEGER NOT NULL, `quantity` REAL NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`db_guid`, `client_guid`, `item_guid`, `doc_guid`))")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "agent_database")
                    .addMigrations(
                        MIGRATION_13_14,
                        MIGRATION_14_15,
                        MIGRATION_15_16,
                        MIGRATION_16_17,
                        MIGRATION_17_18,
                        MIGRATION_18_19,
                        MIGRATION_19_20,
                        MIGRATION_20_21,
                        MIGRATION_21_22,
                        MIGRATION_22_23,
                        MIGRATION_23_24,
                        MIGRATION_24_25,
                        MIGRATION_25_26,
                        MIGRATION_26_27,
                        MIGRATION_27_28,
                        MIGRATION_28_29,
                        MIGRATION_29_30,
                        MIGRATION_30_31,
                        MIGRATION_31_32,
                        MIGRATION_32_33,
                        MIGRATION_33_34,
                        MIGRATION_34_35,
                        MIGRATION_35_36,
                    )
                    .build()
                INSTANCE = instance
                return instance
            }
        }

    }
}