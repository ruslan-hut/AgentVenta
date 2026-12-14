package ua.com.programmer.agentventa.presentation.common.viewmodel

data class SharedParameters(
    val filter: String = "",
    val groupGuid: String = "",
    val docGuid: String = "",
    val docType: String = "",
    val clientGuid: String = "",
    val companyGuid: String = "",
    val company: String = "",
    val storeGuid: String = "",
    val store: String = "",
    val sortByName: Boolean = false,
    val restsOnly: Boolean = false,
    val ignoreBarcodeReads: Boolean = false,
    val defaultQuantity: Double = 0.0,
    val briefItemEditor: Boolean = false,
    val highlightOrderedItems: Boolean = false,
    val clientProducts: Boolean = false,
    val priceType: String = "",
    val currentAccount: String = "",
)

/** True when the product list picks for a document that has a client. */
val SharedParameters.hasDocumentClient: Boolean
    get() = docGuid.isNotBlank() && clientGuid.isNotBlank()
