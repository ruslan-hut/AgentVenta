package ua.com.programmer.agentventa.domain.repository

import kotlinx.coroutines.flow.Flow
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.Company
import ua.com.programmer.agentventa.data.local.entity.DocumentTotals
import ua.com.programmer.agentventa.data.local.entity.LOrderContent
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.data.local.entity.OrderContent
import ua.com.programmer.agentventa.data.local.entity.PaymentType
import ua.com.programmer.agentventa.data.local.entity.PreviousOrderContent
import ua.com.programmer.agentventa.data.local.entity.PriceType
import ua.com.programmer.agentventa.data.local.entity.Store
import java.util.Date

interface OrderRepository: DocumentRepository<Order> {

    override fun getDocument(guid: String): Flow<Order>
    override suspend fun newDocument(): Order?
    override fun getDocuments(filter: String, listDate: Date?): Flow<List<Order>>
    override suspend fun updateDocument(document: Order): Boolean

    suspend fun getOrder(guid: String): Order?
    suspend fun getClient(guid: String): Client?
    suspend fun getDocumentTotals(guid: String): DocumentTotals
    fun watchDocumentTotals(guid: String): Flow<DocumentTotals>
    fun getDocumentContent(guid: String): Flow<List<LOrderContent>>
    suspend fun getContent(guid: String): List<LOrderContent>
    suspend fun getContentLine(guid: String, productGuid: String): OrderContent
    suspend fun updateContentLine(contentLine: OrderContent): Boolean
    suspend fun copyPreviousContent(guid: String, clientGuid: String): Boolean
    suspend fun getPriceTypes(): List<PriceType>
    suspend fun getPaymentTypes(): List<PaymentType>
    suspend fun getCompanies(): List<Company>
    suspend fun getStores(): List<Store>
    suspend fun updateLocation(document: Order): Boolean
    suspend fun setCompany(guid: String, company: Company)
    suspend fun setStore(guid: String, store: Store)
    suspend fun setClient(guid: String, client: Client)
    suspend fun getPreviousOrderContent(clientGuid: String): List<PreviousOrderContent>
    suspend fun recalculateContentPrices(orderGuid: String, priceType: String)
    suspend fun setFiscalState(guid: String, state: Int)
    suspend fun markFiscalRegistered(guid: String)
    suspend fun copyContent(fromGuid: String, toGuid: String)
}