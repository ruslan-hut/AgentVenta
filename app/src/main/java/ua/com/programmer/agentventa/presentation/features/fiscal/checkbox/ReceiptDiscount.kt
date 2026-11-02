package ua.com.programmer.agentventa.presentation.features.fiscal.checkbox

import com.google.gson.annotations.SerializedName

data class ReceiptDiscount(
    @SerializedName("type") val type: String = "",
    @SerializedName("mode") val mode: String = "",
    @SerializedName("value") val value: Int = 0,
)
