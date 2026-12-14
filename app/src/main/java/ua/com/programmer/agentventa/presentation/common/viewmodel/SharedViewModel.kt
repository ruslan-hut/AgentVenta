package ua.com.programmer.agentventa.presentation.common.viewmodel

import android.content.SharedPreferences
import android.widget.ImageView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.asLiveData
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.com.programmer.agentventa.data.local.entity.ClientImage
import ua.com.programmer.agentventa.data.local.entity.Company
import ua.com.programmer.agentventa.data.local.entity.Debt
import ua.com.programmer.agentventa.data.local.entity.DocumentTotals
import ua.com.programmer.agentventa.data.local.entity.LClient
import ua.com.programmer.agentventa.data.local.entity.LProduct
import ua.com.programmer.agentventa.data.local.entity.PaymentType
import ua.com.programmer.agentventa.data.local.entity.PriceType
import ua.com.programmer.agentventa.data.local.entity.Store
import ua.com.programmer.agentventa.data.local.entity.UserAccount
import ua.com.programmer.agentventa.data.local.entity.fileName
import ua.com.programmer.agentventa.data.remote.Result
import ua.com.programmer.agentventa.infrastructure.logger.Logger
import ua.com.programmer.agentventa.domain.repository.CommonRepository
import ua.com.programmer.agentventa.domain.repository.FilesRepository
import ua.com.programmer.agentventa.domain.repository.OrderRepository
import ua.com.programmer.agentventa.presentation.features.settings.UserOptions
import java.io.File
import java.util.GregorianCalendar
import javax.inject.Inject
import androidx.core.content.edit

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SharedViewModel @Inject constructor(
    private val filesRepository: FilesRepository,
    private val logger: Logger,
    private val imageLoadingManager: ImageLoadingManager,
    private val orderRepository: OrderRepository,
    private val commonRepository: CommonRepository,
    private val preference: SharedPreferences,
    private val accountStateManager: AccountStateManager,
    private val syncManager: SyncManager,
) : ViewModel() {

    private val logTag = "AV-Shared"

    // Account state from AccountStateManager
    private val _currentAccount = MutableStateFlow(UserAccount(guid = ""))
    val currentAccountFlow: StateFlow<UserAccount> = _currentAccount.asStateFlow()

    // LiveData for XML binding and legacy observe() calls
    val currentAccount: androidx.lifecycle.LiveData<UserAccount> = _currentAccount.asLiveData()

    val options: UserOptions get() = accountStateManager.options.value

    private var documentScreen = 0
    val priceTypes: List<PriceType> get() = accountStateManager.priceTypes.value
    val paymentTypes: List<PaymentType> get() = accountStateManager.paymentTypes.value

    // Barcode state — Channel delivers each value exactly once
    private val _barcode = Channel<String>(Channel.BUFFERED)
    val barcodeFlow: Flow<String> = _barcode.receiveAsFlow()

    // Shared parameters state
    private val _sharedParams = MutableStateFlow(SharedParameters())
    val sharedParamsFlow: StateFlow<SharedParameters> = _sharedParams.asStateFlow()
    val sharedParams: androidx.lifecycle.LiveData<SharedParameters> = _sharedParams.asLiveData()

    // Sync state (delegated to SyncManager)
    val updateStateFlow: StateFlow<Result?> = syncManager.updateState
    val updateState: androidx.lifecycle.LiveData<Result?> = syncManager.updateState.asLiveData()

    val isRefreshingFlow: StateFlow<Boolean> = syncManager.isRefreshing
    val isRefreshing: androidx.lifecycle.LiveData<Boolean> = syncManager.isRefreshing.asLiveData()

    val progressMessageFlow: StateFlow<String> = syncManager.progressMessage
    val progressMessage: String get() = syncManager.progressMessage.value

    val syncEvents = syncManager.syncEvents

    // Snackbar events for sync notifications
    val snackbarEvents = syncManager.snackbarEvents

    var cacheDir: File? = null
        private set

    // Document totals as StateFlow
    private val _documentTotalsFlow: StateFlow<DocumentTotals> = _sharedParams
        .flatMapLatest { params ->
            if (params.docGuid.isEmpty()) flowOf(DocumentTotals())
            else orderRepository.watchDocumentTotals(params.docGuid)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = DocumentTotals()
        )
    val documentTotals: androidx.lifecycle.LiveData<DocumentTotals> = _documentTotalsFlow.asLiveData()

    var selectClientAction: (LClient, () -> Unit) -> Unit = { _, _ -> }
    var selectProductAction: (LProduct?, () -> Unit) -> Unit = { _, _ -> }
    var selectParentDocumentAction: (Debt, () -> Unit) -> Unit = { _, _ -> }

    fun toggleSortByName() {
        val newValue = !_sharedParams.value.sortByName
        _sharedParams.value = _sharedParams.value.copy(sortByName = newValue)
        preference.edit { putBoolean("sort_by_name", newValue) }
    }

    fun toggleRestsOnly() {
        val newValue = !_sharedParams.value.restsOnly
        _sharedParams.value = _sharedParams.value.copy(restsOnly = newValue)
        preference.edit { putBoolean("show_rests_only", newValue) }
    }

    fun setRestsOnly(value: Boolean) {
        _sharedParams.value = _sharedParams.value.copy(restsOnly = value)
    }

    fun setSortByName(value: Boolean) {
        _sharedParams.value = _sharedParams.value.copy(sortByName = value)
    }

    fun toggleClientProducts() {
        _sharedParams.value = _sharedParams.value.copy(clientProducts = !_sharedParams.value.clientProducts)
    }

    fun setPrice(description: String) {
        _sharedParams.value = _sharedParams.value.copy(priceType = getPriceTypeCode(description))
    }

    fun setPriceByCode(code: String) {
        _sharedParams.value = _sharedParams.value.copy(priceType = code)
    }

    fun setDocumentGuid(
        type: String = "",
        guid: String = "",
        companyGuid: String = "",
        storeGuid: String = "",
        clientGuid: String = "",
    ) {
        if (guid.isBlank()) {
            _sharedParams.value = _sharedParams.value.copy(docType = type, docGuid = guid, clientGuid = "")
        } else {
            _sharedParams.value = _sharedParams.value.copy(
                docType = type,
                docGuid = guid,
                clientGuid = clientGuid,
                companyGuid = companyGuid,
                company = accountStateManager.findCompany(companyGuid)?.description ?: "",
                storeGuid = storeGuid,
                store = accountStateManager.findStore(storeGuid)?.description ?: "",
            )
        }
    }

    fun setCompany(guid: String) {
        _sharedParams.value = _sharedParams.value.copy(
            companyGuid = guid,
            company = accountStateManager.findCompany(guid)?.description ?: "",
        )
    }

    fun setStore(guid: String) {
        _sharedParams.value = _sharedParams.value.copy(
            storeGuid = guid,
            store = accountStateManager.findStore(guid)?.description ?: "",
        )
    }

    private fun setDefaults() {
        val company = accountStateManager.defaultCompany.value
        val store = accountStateManager.defaultStore.value

        _sharedParams.value = _sharedParams.value.copy(
            company = company.description,
            companyGuid = company.guid,
            store = store.description,
            storeGuid = store.guid,
        )
    }

    // Delegate to AccountStateManager
    fun getPriceTypeCode(description: String): String = accountStateManager.getPriceTypeCode(description)
    fun getPriceDescription(code: String): String = accountStateManager.getPriceDescription(code)
    fun getPaymentType(description: String): PaymentType = accountStateManager.getPaymentType(description)

    /**
     * Document screens share the state below, and a closing screen is destroyed only when
     * its exit transition ends, by which time the next one may already be open. A screen
     * takes a token when its view is created and cleans up only while the token is current.
     */
    fun attachDocumentScreen(): Int = ++documentScreen

    fun isCurrentDocumentScreen(token: Int): Boolean = token == documentScreen

    fun clearActions() {
        setDocumentGuid()
        selectClientAction = { _, _ -> }
        selectProductAction = { _, _ -> }
        selectParentDocumentAction = { _, _ -> }
    }

    fun setCacheDir(dir: File) {
        cacheDir = dir
        imageLoadingManager.setCacheDir(dir)
    }

    fun fileInCache(fileName: String): File = imageLoadingManager.fileInCache(fileName)

    fun deleteFileInCache(fileName: String) = imageLoadingManager.deleteFileInCache(fileName)

    init {
        deleteOldData()
        logger.cleanUp()

        // Listen for account changes
        accountStateManager.addAccountChangeListener { account ->
            imageLoadingManager.configure(account)
            _sharedParams.value = _sharedParams.value.copy(
                currentAccount = account.guid,
                priceType = "",
            )
            _currentAccount.value = account
            setDefaults()
        }

        // Load preferences
        _sharedParams.value = _sharedParams.value.copy(
            restsOnly = preference.getBoolean("show_rests_only", false),
            sortByName = preference.getBoolean("sort_by_name", false),
            ignoreBarcodeReads = preference.getBoolean("ignore_sequential_barcodes", false),
            defaultQuantity = readDefaultQuantity(),
            briefItemEditor = preference.getBoolean("item_editor_short_screen", false),
            highlightOrderedItems = preference.getBoolean("highlight_goods_in_order", false)
        )
    }

    private fun readDefaultQuantity(): Double {
        return preference.getString("default_item_quantity", "")
            ?.replace(",", ".")
            ?.toDoubleOrNull() ?: 0.0
    }

    fun setDefaultQuantity(value: Double) {
        _sharedParams.value = _sharedParams.value.copy(defaultQuantity = value)
    }

    fun setBriefItemEditor(value: Boolean) {
        _sharedParams.value = _sharedParams.value.copy(briefItemEditor = value)
    }

    fun setHighlightOrderedItems(value: Boolean) {
        _sharedParams.value = _sharedParams.value.copy(highlightOrderedItems = value)
    }

    fun loadImage(product: LProduct, view: ImageView, rotation: Int = 0) {
        imageLoadingManager.loadProductImage(product, view, rotation, options.loadImages)
    }

    fun loadClientImage(image: ClientImage, view: ImageView, rotation: Int = 0) {
        imageLoadingManager.loadClientImage(image, view, rotation)
    }

    fun callDiffSync(afterSync: () -> Unit) {
        syncManager.callDiffSync(viewModelScope, afterSync)
    }

    fun callFullSync(afterSync: () -> Unit) {
        syncManager.callFullSync(viewModelScope, afterSync)
    }

    fun callPrintDocument(guid: String, afterSync: (Boolean) -> Unit) {
        syncManager.callPrintDocument(viewModelScope, guid, cacheDir, afterSync)
    }

    fun addProgressText(text: String) {
        syncManager.addProgressText(text)
    }

    fun saveClientImage(clientGuid: String, imageGuid: String) {
        val image = ClientImage(
            databaseId = _sharedParams.value.currentAccount,
            clientGuid = clientGuid,
            guid = imageGuid,
            url = "",
            description = "",
            timestamp = System.currentTimeMillis(),
            isLocal = 1,
            isSent = 0,
            isDefault = 0,
        )
        val imageFile = fileInCache(image.fileName())
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val imageWithData = if (imageFile.exists()) {
                    image.copy(url = imageLoadingManager.encodeBase64(imageFile))
                } else {
                    logger.e(logTag, "client image file not found: $imageGuid")
                    image
                }
                filesRepository.saveClientImage(imageWithData)
            }
        }
    }

    fun onBarcodeRead(value: String) {
        if (value.isBlank()) return
        _barcode.trySend(value)
    }

    private fun deleteOldData() {
        val currentTime = GregorianCalendar.getInstance().timeInMillis / 1000
        val from = currentTime - 60 * 24 * 60 * 60
        viewModelScope.launch {
            commonRepository.cleanup(from)
        }
    }

    fun getCompanies(loadList: (List<Company>) -> Unit) {
        loadList(accountStateManager.companies.value)
    }

    fun getStores(loadList: (List<Store>) -> Unit) {
        loadList(accountStateManager.stores.value)
    }
}
