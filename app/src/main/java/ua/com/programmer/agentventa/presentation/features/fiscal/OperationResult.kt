package ua.com.programmer.agentventa.presentation.features.fiscal

data class OperationResult(
    val success: Boolean = false,
    val message: String = "",
    val fileId: String = "",
    val receiptId: String = "",
    // The order this result belongs to; empty for operations not tied to an order.
    val orderGuid: String = "",
)
