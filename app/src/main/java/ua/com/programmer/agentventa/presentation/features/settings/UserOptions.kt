package ua.com.programmer.agentventa.presentation.features.settings

import org.json.JSONObject
import ua.com.programmer.agentventa.extensions.CLIENT_SALES_DAYS_DEFAULT

data class UserOptions(
    val isEmpty: Boolean,
    val userId: String = "",
    val allowPriceTypeChoose: Boolean = false,
    val allowReturn: Boolean = false,
    val allowDelivery: Boolean = false,
    val requireDeliveryDate: Boolean = false,
    val useDeliveryDate: Boolean = false,
    val locations: Boolean = false,
    val lastLocationTime: Long = 0,
    val sendPushToken: Boolean = false,
    val loadImages: Boolean = false,
    val watchList: String = "",
    val checkOrderLocation: Boolean = false,
    val read: Boolean = false,
    val token: String = "",
    val write: Boolean = false,
    val license: String = "",
    val editLocations: Boolean = false,
    val currency: String = "",
    val printingEnabled: Boolean = false,
    val showClientPriceOnly: Boolean = false,
    val setClientPrice: Boolean = false,
    val differentialUpdates: Boolean = false,
    val clientsLocations: Boolean = false,
    val clientsDirections: Boolean = false,
    val clientsProducts: Boolean = false,
    val clientSalesDays: Int = CLIENT_SALES_DAYS_DEFAULT,
    val defaultClient: String = "",
    val useDemands: Boolean = false,
    val useCompanies: Boolean = false,
    val useStores: Boolean = false,
    val usePackageMark: Boolean = false,
    val fiscalNumber: String = "",
    val fiscalCashier: String = "",
    val fiscalDeviceId: String = "",
    val fiscalProvider: String = "",
    val allowPaymentType: Boolean = true,
    val defaultPaymentType: String = "",
    val complexDiscounts: Boolean = false,
    val allowPriceEdit: Boolean = false,
    val allowDiscountEdit: Boolean = false,
    val debugLogsEnabled: Boolean = false,
)

fun UserOptions.toJson(): String {
    val json = JSONObject()
    json.put("userId", userId)
    json.put("allowPriceTypeChoose", allowPriceTypeChoose)
    json.put("allowReturn", allowReturn)
    json.put("allowDelivery", allowDelivery)
    json.put("requireDeliveryDate", requireDeliveryDate)
    json.put("useDeliveryDate", useDeliveryDate)
    json.put("locations", locations)
    json.put("lastLocationTime", lastLocationTime)
    json.put("sendPushToken", sendPushToken)
    json.put("loadImages", loadImages)
    json.put("watchList", watchList)
    json.put("checkOrderLocation", checkOrderLocation)
    json.put("read", read)
    json.put("token", token)
    json.put("write", write)
    json.put("license", license)
    json.put("editLocations", editLocations)
    json.put("currency", currency)
    json.put("printingEnabled", printingEnabled)
    json.put("showClientPriceOnly", showClientPriceOnly)
    json.put("setClientPrice", setClientPrice)
    json.put("differentialUpdates", differentialUpdates)
    json.put("clientsLocations", clientsLocations)
    json.put("clientsDirections", clientsDirections)
    json.put("clientsProducts", clientsProducts)
    json.put("clientSalesDays", clientSalesDays)
    json.put("defaultClient", defaultClient)
    json.put("useDemands", useDemands)
    json.put("useCompanies", useCompanies)
    json.put("useStores", useStores)
    json.put("usePackageMark", usePackageMark)
    json.put("fiscalNumber", fiscalNumber)
    json.put("fiscalCashier", fiscalCashier)
    json.put("fiscalDeviceId", fiscalDeviceId)
    json.put("fiscalProvider", fiscalProvider)
    json.put("allowPaymentType", allowPaymentType)
    json.put("defaultPaymentType", defaultPaymentType)
    json.put("complexDiscounts", complexDiscounts)
    json.put("allowPriceEdit", allowPriceEdit)
    json.put("allowDiscountEdit", allowDiscountEdit)
    json.put("debugLogsEnabled", debugLogsEnabled)
    return json.toString()
}
