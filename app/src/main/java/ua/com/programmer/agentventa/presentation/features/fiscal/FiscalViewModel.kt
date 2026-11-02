package ua.com.programmer.agentventa.presentation.features.fiscal

import android.content.SharedPreferences
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.com.programmer.agentventa.R
import ua.com.programmer.agentventa.data.local.entity.UserAccount
import ua.com.programmer.agentventa.infrastructure.config.CachingDns
import ua.com.programmer.agentventa.presentation.features.fiscal.checkbox.Checkbox
import ua.com.programmer.agentventa.infrastructure.logger.Logger
import ua.com.programmer.agentventa.domain.repository.OrderRepository
import ua.com.programmer.agentventa.domain.repository.UserAccountRepository
import ua.com.programmer.agentventa.presentation.features.settings.UserOptions
import ua.com.programmer.agentventa.presentation.features.settings.UserOptionsBuilder
import ua.com.programmer.agentventa.utility.Constants
import ua.com.programmer.agentventa.utility.ResourceProvider
import java.io.File
import javax.inject.Inject
import kotlin.reflect.KSuspendFunction2

@HiltViewModel
class FiscalViewModel @Inject constructor(
    private val resourceProvider: ResourceProvider,
    private val userAccountRepository: UserAccountRepository,
    private val orderRepository: OrderRepository,
    private val preferences: SharedPreferences,
    private val cachingDns: CachingDns,
    private val logger: Logger
): ViewModel() {

    val isLoading = MutableLiveData<Boolean>()
    val message = MutableLiveData<String>()
    val state = MutableLiveData<FiscalState>()
    val operationResult = MutableLiveData<OperationResult?>()

    var fiscalOptions = FiscalOptions()
    private var fiscalService: FiscalService? = null

    init {
        viewModelScope.launch {
            userAccountRepository.currentAccount.collect {
                val account = it ?: UserAccount(guid = "")
                val userOptions = UserOptionsBuilder.build(account)
                if (userOptions.fiscalProvider.isEmpty()) {
                    fiscalService = null
                    fiscalOptions = FiscalOptions()
                }
            }
        }
    }

    fun clearOperationResult() {
        operationResult.value = null
    }

    /**
     * Initialises fiscal options and service based on the given user options.
     *
     * @param userOptions The options for the current user containing fiscal settings.
     * @return Boolean indicating success or failure of initialisation.
     * - Returns `false` if the `fiscalProvider` field in the `userOptions` is empty.
     * - Otherwise, it initialises `fiscalOptions` based on `userOptions`.
     * - Checks if the current `fiscalService` matches the `fiscalProvider` in `userOptions`.
     * - If not, it re-initialises `fiscalService` accordingly.
     * - Updates the `state` to reflect the current state of `fiscalService`.
     * - Returns `true` if `fiscalService` is successfully initialised, otherwise returns `false`.
     */
    fun initialise(userOptions: UserOptions, cache: File?): Boolean {
        if (userOptions.fiscalProvider.isEmpty()) {
            fiscalService = null
            fiscalOptions = FiscalOptions()
            return false
        }
        fiscalOptions = FiscalOptions(
            fiscalNumber = userOptions.fiscalNumber,
            cashier = userOptions.fiscalCashier,
            provider = userOptions.fiscalProvider,
            deviceId = userOptions.fiscalDeviceId,
            fileDir = cache,
            useTextPrinter = preferences.getBoolean("use_in_fiscal_service", false),
            printAreaWidth = preferences.getInt("print_area_width", 32),
        )
        val id = fiscalService?.serviceId ?: ""
        if (id != userOptions.fiscalProvider) {
            fiscalService = when (userOptions.fiscalProvider) {
                Constants.FISCAL_PROVIDER_CHECKBOX -> Checkbox(
                    orderRepository,
                    preferences,
                    cachingDns,
                    logNetworkError = { logger.w("AV-Fiscal", it) },
                )
                else -> null
            }
        }
        state.value = fiscalService?.currentState()
        return fiscalService != null
    }

    fun isNotReady() = fiscalService == null

    fun canCheckReceipt() = fiscalService != null && isLoading.value != true && state.value?.authorized == true

    fun onCashierLogin() {
        callService(FiscalService::cashierLogin) {
            operationResult.value = it
        }
    }

    fun onCashierLogout() {
        callService(FiscalService::cashierLogout){
            operationResult.value = it
        }
    }

    fun onCheckStatus() {
        callService(FiscalService::checkStatus){
            operationResult.value = it
        }
    }

    fun onOpenShift() {
        callService(FiscalService::openShift){
            operationResult.value = it
        }
    }

    fun onCloseShift() {
        callService(FiscalService::closeShift){
            operationResult.value = it
        }
    }

    fun onCreateXReport() {
        callService(FiscalService::createXReport){
            operationResult.value = it
        }
    }

    fun createReceipt(orderGuid: String) {
        fiscalOptions = fiscalOptions.copy(orderGuid = orderGuid)
        callService(FiscalService::createReceipt, orderGuid){
            operationResult.value = it
        }
    }

    fun checkReceipt(orderGuid: String) {
        fiscalOptions = fiscalOptions.copy(orderGuid = orderGuid)
        callService(FiscalService::checkReceipt, orderGuid){
            operationResult.value = it
        }
    }

    fun createServiceReceipt(value: Int) {
        fiscalOptions = fiscalOptions.copy(value = value)
        callService(FiscalService::createServiceReceipt){
            operationResult.value = it
        }
    }

    fun getReceipt(orderGuid: String) {
        fiscalOptions = fiscalOptions.copy(orderGuid = orderGuid)
        callService(FiscalService::getReceipt, orderGuid){
            operationResult.value = it
        }
    }

    fun getReceiptText(orderGuid: String) {
        fiscalOptions = fiscalOptions.copy(orderGuid = orderGuid)
        callService(FiscalService::getReceiptText, orderGuid){
            operationResult.value = it
        }
    }

    private fun callService(
        action: KSuspendFunction2<FiscalService, FiscalOptions, OperationResult>,
        orderGuid: String = "",
        onResult: (OperationResult) -> Unit = {}
    ) {
        if (isLoading.value == true) {
            onResult(OperationResult(false, resourceProvider.getString(R.string.fiscal_service_busy), orderGuid = orderGuid))
            return
        }
        if (fiscalService == null) {
            onResult(OperationResult(false, resourceProvider.getString(R.string.fiscal_service_not_connected), orderGuid = orderGuid))
            return
        }
        isLoading.value = true
        viewModelScope.launch{
            var actionResult = OperationResult(false, resourceProvider.getString(R.string.fiscal_request_failed))
            try {
                withContext(Dispatchers.IO) {
                    fiscalService?.let {service ->
                        val initResult = service.init(fiscalOptions)
                        actionResult = if (initResult.success) {
                            action(service, fiscalOptions)
                        } else {
                            initResult
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionResult = OperationResult(false, "${resourceProvider.getString(R.string.fiscal_request_failed)}: ${e.message}")
            }
            if (!actionResult.success) {
                logger.w("AV-Fiscal", "${action.name} $orderGuid: ${actionResult.message}")
            }
            actionResult = actionResult.copy(orderGuid = orderGuid)
            state.value = fiscalService?.currentState() ?: FiscalState()
            isLoading.value = false
            withContext(Dispatchers.Main) {
                onResult(actionResult)
            }
        }
    }
}