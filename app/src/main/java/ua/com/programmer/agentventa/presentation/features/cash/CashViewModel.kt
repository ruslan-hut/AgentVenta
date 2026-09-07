package ua.com.programmer.agentventa.presentation.features.cash

import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.com.programmer.agentventa.data.local.entity.Cash
import ua.com.programmer.agentventa.data.local.entity.Client
import ua.com.programmer.agentventa.data.local.entity.Debt
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.presentation.common.document.DocumentViewModel
import ua.com.programmer.agentventa.domain.result.DomainException
import ua.com.programmer.agentventa.domain.result.Result
import ua.com.programmer.agentventa.domain.usecase.cash.EnableCashEditUseCase
import ua.com.programmer.agentventa.domain.usecase.cash.SaveCashUseCase
import ua.com.programmer.agentventa.domain.usecase.cash.ValidateCashUseCase
import ua.com.programmer.agentventa.di.CoroutineModule.IoDispatcher
import ua.com.programmer.agentventa.infrastructure.logger.Logger
import ua.com.programmer.agentventa.domain.repository.CashRepository
import javax.inject.Inject

@HiltViewModel
class CashViewModel @Inject constructor(
    private val cashRepository: CashRepository,
    private val validateCashUseCase: ValidateCashUseCase,
    private val saveCashUseCase: SaveCashUseCase,
    private val enableCashEditUseCase: EnableCashEditUseCase,
    logger: Logger,
    @IoDispatcher ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : DocumentViewModel<Cash>(
    repository = cashRepository,
    logger = logger,
    logTag = "AV-CashVM",
    emptyDocument = { Cash(guid = "") },
    ioDispatcher = ioDispatcher
) {

    private val cash get() = currentDocument

    override fun getDocumentGuid(document: Cash): String = document.guid

    override fun markAsProcessed(document: Cash): Cash =
        document.copy(isProcessed = 1)

    override fun enableEdit() {
        viewModelScope.launch {
            enableCashEditUseCase(cash)
        }
    }

    override fun isNotEditable(): Boolean = cash.isProcessed > 0

    override fun onEditNotes(notes: String) {
        updateDocument(cash.copy(notes = notes, isSent = 0, isProcessed = 0))
    }

    fun onEditFiscal(isFiscal: Int) {
        updateDocument(cash.copy(isFiscal = isFiscal))
    }

    fun onEditSum(enteredSum: String) {
        val sum = enteredSum.toDoubleOrNull() ?: 0.0
        if (sum == cash.sum) return
        val updated = cash.copy(sum = sum)
        // committed on focus loss / onPause, so the write must survive the fragment going away
        viewModelScope.launch(NonCancellable) {
            withContext(ioDispatcher) { cashRepository.updateDocument(updated) }
        }
    }

    fun saveDocument(enteredSum: String) {
        val sum = enteredSum.toDoubleOrNull() ?: 0.0
        val updated = cash.copy(sum = sum)
        val processed = markAsProcessed(updated)
        updateDocumentWithResult(processed)
    }

    /**
     * Validate cash document using use case.
     * Returns validation error message or null if valid.
     */
    suspend fun validateCash(): String? {
        return when (val result = validateCashUseCase(cash)) {
            is Result.Success -> null
            is Result.Error -> {
                when (val ex = result.exception) {
                    is DomainException.ValidationError -> ex.message
                    else -> ex.message
                }
            }
        }
    }

    fun onParentDocumentSelected(debt: Debt) {
        val sum = if (cash.sum <= 0.0) debt.sum else cash.sum
        updateDocument(
            cash.copy(
                referenceGuid = debt.docGuid,
                reference = debt.docId,
                sum = sum,
                isSent = 0,
                isProcessed = 0,
            )
        )
    }

    fun setClient(clientGuid: String?) {
        if (clientGuid.isNullOrEmpty() || cash.guid.isEmpty()) return
        if (cash.clientGuid.isNotEmpty()) return
        val docGuid = cash.guid
        viewModelScope.launch {
            val client = cashRepository.getClient(clientGuid) ?: return@launch
            cashRepository.setClient(docGuid, client)
        }
    }

    fun onClientClick(client: LClient, popUp: () -> Unit) {
        val docGuid = cash.guid
        viewModelScope.launch {
            val clientData = Client(
                guid = client.guid,
                description = client.description,
            )
            cashRepository.setClient(docGuid, clientData)
            popUp()
        }
    }
}
