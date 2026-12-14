package ua.com.programmer.agentventa.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import ua.com.programmer.agentventa.presentation.common.viewmodel.SharedParameters
import ua.com.programmer.agentventa.data.local.dao.ProductDao
import ua.com.programmer.agentventa.data.local.entity.LPrice
import ua.com.programmer.agentventa.data.local.entity.LProduct
import ua.com.programmer.agentventa.extensions.asFilter
import ua.com.programmer.agentventa.extensions.asInt
import ua.com.programmer.agentventa.extensions.clientSalesWindowStart
import ua.com.programmer.agentventa.extensions.salesByProduct
import ua.com.programmer.agentventa.presentation.common.viewmodel.hasDocumentClient
import ua.com.programmer.agentventa.presentation.features.settings.UserOptionsBuilder
import ua.com.programmer.agentventa.domain.repository.ProductRepository
import ua.com.programmer.agentventa.domain.repository.UserAccountRepository
import javax.inject.Inject

class ProductRepositoryImpl @Inject constructor(
    private val productDao: ProductDao,
    private val userAccountRepository: UserAccountRepository
) : ProductRepository {

    private suspend fun getCurrentDbGuid(): String = userAccountRepository.currentAccountGuid.first()

    override fun getProduct(guid: String): Flow<LProduct> {
        return userAccountRepository.currentAccountGuid.flatMapLatest { currentDbGuid ->
            productDao.getProductOrderContent(currentDbGuid, guid, "", "").map {
                it ?: LProduct()
            }
        }
    }

    override fun getProduct(guid: String, orderGuid: String, priceType: String): Flow<LProduct> {
        return userAccountRepository.currentAccountGuid.flatMapLatest { currentDbGuid ->
            productDao.getProductOrderContent(currentDbGuid, guid, orderGuid, priceType).map {
                it ?: LProduct()
            }
        }
    }

    override fun getProducts(parameters: SharedParameters): Flow<List<LProduct>> {
        if (!parameters.hasDocumentClient) return getProducts(parameters, 0)
        return userAccountRepository.currentAccount
            .map { UserOptionsBuilder.build(it).clientSalesDays }
            .distinctUntilChanged()
            .flatMapLatest { days ->
                getProducts(parameters, clientSalesWindowStart(System.currentTimeMillis(), days))
            }
    }

    private fun getProducts(parameters: SharedParameters, salesFrom: Long): Flow<List<LProduct>> {
        val withClient = parameters.hasDocumentClient
        val clientOnly = (withClient && parameters.clientProducts).asInt()
        val products = if (parameters.storeGuid.isNotBlank()) {
            productDao.getProductsWithRests(
                filter = parameters.filter.asFilter(),
                group = parameters.groupGuid,
                order = parameters.docGuid,
                restOnly = parameters.restsOnly.asInt(),
                sortByName = parameters.sortByName.asInt(),
                type = parameters.priceType,
                dbGuid = parameters.currentAccount,
                company = parameters.companyGuid,
                store = parameters.storeGuid,
                client = parameters.clientGuid,
                clientOnly = clientOnly,
                salesFrom = salesFrom,
            )
        }else{
            productDao.getProducts(
                filter = parameters.filter.asFilter(),
                group = parameters.groupGuid,
                order = parameters.docGuid,
                restOnly = parameters.restsOnly.asInt(),
                sortByName = parameters.sortByName.asInt(),
                type = parameters.priceType,
                dbGuid = parameters.currentAccount,
                client = parameters.clientGuid,
                clientOnly = clientOnly,
                salesFrom = salesFrom,
            )
        }
        if (!withClient) return products
        val sales = productDao.getClientSales(parameters.currentAccount, parameters.clientGuid, salesFrom)
            .map { it.salesByProduct() }
        return combine(products, sales) { list, salesMap ->
            if (salesMap.isEmpty()) list
            else list.map { product ->
                salesMap[product.guid]?.let { product.copy(clientSales = it) } ?: product
            }
        }
    }

    override fun fetchProductPrices(guid: String, currentPriceType: String): Flow<List<LPrice>> {
        return userAccountRepository.currentAccountGuid.flatMapLatest { currentDbGuid ->
            productDao.fetchProductPrices(currentDbGuid, guid, currentPriceType).map {
                it ?: emptyList()
            }
        }
    }

    override fun getGroupsInOrder(orderGuid: String): Flow<List<String>> {
        if (orderGuid.isEmpty()) return flowOf(emptyList())
        return userAccountRepository.currentAccountGuid.flatMapLatest { currentDbGuid ->
            productDao.getGroupsInOrder(currentDbGuid, orderGuid)
        }
    }

    override suspend fun getProductByBarcode(barcode: String, orderGuid: String, priceType: String
    ): LProduct? {
        val currentDbGuid = getCurrentDbGuid()
        return productDao.getProductByBarcode(currentDbGuid, "$barcode%", orderGuid, priceType)
    }

}