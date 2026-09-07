package ua.com.programmer.agentventa.fake

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import ua.com.programmer.agentventa.data.local.entity.Cash
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.Company
import ua.com.programmer.agentventa.data.local.entity.DocumentTotals
import ua.com.programmer.agentventa.domain.repository.CashRepository
import java.util.*

/**
 * Fake implementation of CashRepository for testing.
 * Provides in-memory storage for cash documents.
 */
class FakeCashRepository(
    private val currentAccountGuid: String = FakeUserAccountRepository.TEST_ACCOUNT_GUID
) : CashRepository {

    private val cashDocuments = MutableStateFlow<List<Cash>>(emptyList())
    private val clients = MutableStateFlow<List<Client>>(emptyList())
    private val companies = MutableStateFlow<List<Company>>(emptyList())

    override fun getDocument(guid: String): Flow<Cash> = cashDocuments.map { list ->
        list.firstOrNull { it.guid == guid } ?: Cash(guid = guid, databaseId = currentAccountGuid)
    }

    override suspend fun newDocument(): Cash? {
        val now = Date()
        val cash = Cash(
            guid = UUID.randomUUID().toString(),
            databaseId = currentAccountGuid,
            date = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(now),
            time = now.time,
            isSent = 0,
            isProcessed = 0,
            sum = 0.0
        )
        cashDocuments.value = cashDocuments.value + cash
        return cash
    }

    override fun getDocuments(filter: String, listDate: Date?): Flow<List<Cash>> = cashDocuments.map { list ->
        list.filter { cash ->
            val matchesAccount = cash.databaseId == currentAccountGuid

            val matchesFilter = filter.isEmpty() || cash.client.contains(filter, ignoreCase = true) || cash.number.toString().contains(filter, ignoreCase = true) || cash.notes.contains(filter, ignoreCase = true)

            val matchesDate = listDate == null || try {
                val cashDate = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).parse(cash.date)
                cashDate != null && isSameDay(cashDate, listDate)
            } catch (e: Exception) {
                false
            }

            matchesAccount && matchesFilter && matchesDate
        }
    }

    override suspend fun updateDocument(document: Cash): Boolean {
        val currentList = cashDocuments.value.toMutableList()
        val existingIndex = currentList.indexOfFirst { it.guid == document.guid }

        if (existingIndex >= 0) {
            currentList[existingIndex] = document
        } else {
            currentList.add(document)
        }

        cashDocuments.value = currentList
        return true
    }

    override suspend fun deleteDocument(document: Cash): Boolean {
        val currentList = cashDocuments.value.toMutableList()
        val removed = currentList.removeIf { it.guid == document.guid }
        cashDocuments.value = currentList
        return removed
    }

    override fun getDocumentListTotals(filter: String, listDate: Date?): Flow<List<DocumentTotals>> {
        return getDocuments(filter, listDate).map { cashList ->
            if (cashList.isEmpty()) {
                emptyList()
            } else {
                listOf(calculateTotals(cashList))
            }
        }
    }

    override suspend fun setCompany(guid: String, company: Company) {
        val cash = cashDocuments.value.firstOrNull { it.guid == guid } ?: return
        updateDocument(cash.copy(
            companyGuid = company.guid,
            company = company.description
        ))
    }

    override suspend fun setClient(guid: String, client: Client) {
        val cash = cashDocuments.value.firstOrNull { it.guid == guid } ?: return
        updateDocument(cash.copy(
            clientGuid = client.guid,
            client = client.description
        ))
    }

    override suspend fun getClient(guid: String): Client? =
        clients.value.firstOrNull { it.guid == guid }

    // Test helper methods

    fun addCash(cash: Cash) {
        cashDocuments.value += cash
    }

    fun addClient(client: Client) {
        clients.value += client
    }

    fun addCompany(company: Company) {
        companies.value = companies.value + company
    }

    fun clearAll() {
        cashDocuments.value = emptyList()
        clients.value = emptyList()
        companies.value = emptyList()
    }

    private fun calculateTotals(cashList: List<Cash>): DocumentTotals {
        return DocumentTotals(
            documents = cashList.size,
            returns = 0,
            sum = cashList.sumOf { it.sum },
            sumReturn = 0.0
        )
    }

    private fun isSameDay(date1: Date, date2: Date): Boolean {
        val cal1 = Calendar.getInstance().apply { time = date1 }
        val cal2 = Calendar.getInstance().apply { time = date2 }
        return cal1.get(Calendar.YEAR) == cal2.get(Calendar.YEAR) &&
                cal1.get(Calendar.DAY_OF_YEAR) == cal2.get(Calendar.DAY_OF_YEAR)
    }
}
