package ua.com.programmer.agentventa.data.repository

import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import ua.com.programmer.agentventa.data.local.database.AppDatabase
import ua.com.programmer.agentventa.data.local.entity.ClientSale
import ua.com.programmer.agentventa.data.local.entity.Product
import ua.com.programmer.agentventa.data.local.entity.UserAccount
import ua.com.programmer.agentventa.domain.repository.UserAccountRepository
import ua.com.programmer.agentventa.infrastructure.logger.Logger
import ua.com.programmer.agentventa.utility.Constants
import ua.com.programmer.agentventa.utility.XMap
import ua.com.programmer.agentventa.presentation.features.settings.UserOptionsBuilder
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedParameters

/**
 * Client sales in the product picker, through a real Room database: the DAO window and
 * ordering, the document key, the timestamp cleanup, and the line and filter the repository
 * builds from them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ClientSalesRepositoryTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: ProductRepositoryImpl
    private val account = MutableStateFlow<UserAccount?>(UserAccount(guid = ACCOUNT, options = "{}"))

    private val now = System.currentTimeMillis()
    private val day = 86_400_000L

    @Before
    fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val accounts = mock<UserAccountRepository> { on { currentAccount } doReturn account }
        repository = ProductRepositoryImpl(db.productDao(), accounts)

        db.dataExchangeDao().upsertProductList(listOf(
            product("p1", "Bread"),
            product("p2", "Milk"),
            product("p3", "Salt"),
            product("p4", "Tea"),
        ))
        db.dataExchangeDao().upsertClientSales(listOf(
            sale("c1", "p1", now - 10 * day, 4.0),
            sale("c1", "p1", now - 20 * day, 2.0),
            sale("c1", "p2", now - 31 * day, 5.0),
            sale("c1", "p3", now - 3 * day, 1.0),
            sale("c1", "p3", now - 3 * day + 3_600_000, 1.5),
            sale("c2", "p4", now - day, 7.0),
            sale("c1", "p4", now - day, 1.0, account = "other"),
        ))
        Unit
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `dao returns sales in the window, oldest first, one client only`() = runBlocking<Unit> {
        val sales = db.productDao().getClientSales(ACCOUNT, "c1", now - 30 * day).first()

        assertThat(sales.map { it.itemGuid to it.quantity }).containsExactly(
            "p1" to 2.0, "p1" to 4.0, "p3" to 1.0, "p3" to 1.5,
        ).inOrder()
    }

    @Test
    fun `picker shows sales for the document client`() = runBlocking<Unit> {
        val products = repository.getProducts(params(clientOnly = false)).first().associateBy { it.guid }

        assertThat(products.getValue("p1").clientSales).isEqualTo("2 · 4")
        assertThat(products.getValue("p3").clientSales).isEqualTo("1 · 1.5")
        assertThat(products.getValue("p2").clientSales).isNull()
        assertThat(products.getValue("p4").clientSales).isNull()
    }

    @Test
    fun `sales period comes from the server option`() = runBlocking<Unit> {
        account.value = UserAccount(guid = ACCOUNT, options = """{"clientSalesDays":15}""")

        val products = repository.getProducts(params(clientOnly = false)).first().associateBy { it.guid }
        assertThat(products.getValue("p1").clientSales).isEqualTo("4")

        account.value = UserAccount(guid = ACCOUNT, options = """{"clientSalesDays":40}""")
        val wider = repository.getProducts(params(clientOnly = true)).first().associateBy { it.guid }
        assertThat(wider.getValue("p1").clientSales).isEqualTo("2 · 4")
        assertThat(wider.getValue("p2").clientSales).isEqualTo("5")
    }

    @Test
    fun `missing or zero period falls back to thirty days`() {
        assertThat(UserOptionsBuilder.build(UserAccount(guid = ACCOUNT, options = """{"read":true}""")).clientSalesDays)
            .isEqualTo(30)
        assertThat(UserOptionsBuilder.build(UserAccount(guid = ACCOUNT, options = """{"clientSalesDays":0}""")).clientSalesDays)
            .isEqualTo(30)
        assertThat(UserOptionsBuilder.build(UserAccount(guid = ACCOUNT, options = """{"clientSalesDays":7}""")).clientSalesDays)
            .isEqualTo(7)
    }

    @Test
    fun `client filter keeps only products sold in the window`() = runBlocking<Unit> {
        val products = repository.getProducts(params(clientOnly = true)).first()

        assertThat(products.map { it.guid }).containsExactly("p1", "p3")
    }

    @Test
    fun `no sales line outside a document`() = runBlocking<Unit> {
        val products = repository.getProducts(params(clientOnly = true).copy(docGuid = "")).first()

        assertThat(products.map { it.guid }).containsExactly("p1", "p2", "p3", "p4")
        assertThat(products.all { it.clientSales == null }).isTrue()
    }

    @Test
    fun `redelivered sale overwrites and cleanup drops the previous batch`() = runBlocking<Unit> {
        val dao = db.dataExchangeDao()
        dao.upsertClientSales(listOf(sale("c1", "p1", now - 10 * day, 4.0, timestamp = 2)))
        dao.upsertClientSales(listOf(sale("c1", "p1", now - 10 * day, 4.0, timestamp = 2)))

        dao.deleteClientSales(ACCOUNT, 2)

        val sales = db.productDao().getClientSales(ACCOUNT, "c1", 0).first()
        assertThat(sales.map { it.itemGuid to it.quantity }).containsExactly("p1" to 4.0)
    }

    @Test
    fun `two documents with the same date are two sales, also after redelivery and cleanup`() = runBlocking<Unit> {
        val exchange = DataExchangeRepositoryImpl(db.dataExchangeDao(), mock<Logger>())
        val date = (now - 5 * day) / 1000 * 1000
        exchange.saveData(listOf(
            record("c1", "p2", "doc-a", date, 2.0, timestamp = 10),
            record("c1", "p2", "doc-b", date, 4.0, timestamp = 10),
            record("c1", "p2", "", date, 9.0, timestamp = 10),
        ))
        db.dataExchangeDao().deleteClientSales(ACCOUNT, 10)

        assertThat(repository.getProducts(params(clientOnly = false)).first()
            .first { it.guid == "p2" }.clientSales).isEqualTo("2 · 4")

        exchange.saveData(listOf(
            record("c1", "p2", "doc-b", date, 4.0, timestamp = 20),
            record("c1", "p2", "doc-a", date, 2.0, timestamp = 20),
        ))
        db.dataExchangeDao().deleteClientSales(ACCOUNT, 20)

        val sales = db.productDao().getClientSales(ACCOUNT, "c1", 0).first().filter { it.itemGuid == "p2" }
        assertThat(sales.map { it.documentGuid to it.quantity })
            .containsExactly("doc-a" to 2.0, "doc-b" to 4.0).inOrder()
        assertThat(repository.getProducts(params(clientOnly = false)).first()
            .first { it.guid == "p2" }.clientSales).isEqualTo("2 · 4")
    }

    private fun params(clientOnly: Boolean) = SharedParameters(
        docGuid = "order-1",
        clientGuid = "c1",
        clientProducts = clientOnly,
        sortByName = true,
        currentAccount = ACCOUNT,
    )

    private fun product(guid: String, name: String) = Product(
        databaseId = ACCOUNT,
        guid = guid,
        description = name,
        descriptionLc = name.lowercase(),
    )

    private fun sale(
        client: String,
        item: String,
        date: Long,
        quantity: Double,
        account: String = ACCOUNT,
        timestamp: Long = 1,
        doc: String = "doc-$item-$date",
    ) = ClientSale(account, client, item, doc, date, quantity, timestamp)

    private fun record(client: String, item: String, doc: String, date: Long, quantity: Double, timestamp: Long) = XMap(mapOf(
        "value_id" to Constants.DATA_CLIENT_GOODS,
        "databaseId" to ACCOUNT,
        "client_guid" to client,
        "item_guid" to item,
        "doc_guid" to doc,
        "date" to date,
        "quantity" to quantity,
        "timestamp" to timestamp,
    ))

    private companion object {
        const val ACCOUNT = "account"
    }
}
