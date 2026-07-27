package ua.com.programmer.agentventa.domain.usecase.order

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import ua.com.programmer.agentventa.data.local.entity.Order
import ua.com.programmer.agentventa.domain.result.DomainException
import ua.com.programmer.agentventa.domain.result.Result
import ua.com.programmer.agentventa.domain.usecase.SuspendUseCase
import ua.com.programmer.agentventa.domain.repository.OrderRepository
import javax.inject.Inject

/**
 * Use case for saving/updating an order.
 *
 * Handles:
 * - Validation before save
 * - Marking document as processed
 * - Updating timestamp
 */
class SaveOrderUseCase @Inject constructor(
    private val orderRepository: OrderRepository,
    private val validateOrderUseCase: ValidateOrderUseCase,
    @ua.com.programmer.agentventa.di.CoroutineModule.IoDispatcher dispatcher: CoroutineDispatcher = Dispatchers.IO
) : SuspendUseCase<SaveOrderUseCase.Params, Order>(dispatcher) {

    data class Params(
        val order: Order,
        val markAsProcessed: Boolean = true,
        val requireDeliveryDate: Boolean = false
    )

    override suspend fun execute(params: Params): Result<Order> {
        // Validate order before saving
        val validationResult = validateOrderUseCase(
            ValidateOrderUseCase.Params(params.order, params.requireDeliveryDate)
        )
        if (validationResult is Result.Error) {
            return validationResult
        }

        // Prepare order for save
        val orderToSave = if (params.markAsProcessed) {
            params.order.copy(
                isProcessed = 1,
                timeSaved = System.currentTimeMillis() / 1000
            )
        } else {
            params.order
        }

        // Save to repository
        val saved = orderRepository.updateDocument(orderToSave)
        return if (saved) {
            Result.Success(orderToSave)
        } else {
            Result.Error(DomainException.DatabaseError("Failed to save order"))
        }
    }
}

/**
 * Use case for creating a new order.
 */
class CreateOrderUseCase @Inject constructor(
    private val orderRepository: OrderRepository
) : SuspendUseCase<Unit, Order>() {

    override suspend fun execute(params: Unit): Result<Order> {
        val newOrder = orderRepository.newDocument()
        return if (newOrder != null) {
            Result.Success(newOrder)
        } else {
            Result.Error(DomainException.DatabaseError("Failed to create new order"))
        }
    }
}

/**
 * Use case for deleting an order.
 */
class DeleteOrderUseCase @Inject constructor(
    private val orderRepository: OrderRepository
) : SuspendUseCase<Order, Unit>() {

    override suspend fun execute(params: Order): Result<Unit> {
        orderRepository.deleteDocument(params)
        return Result.Success(Unit)
    }
}

/**
 * Use case for validating an order before save.
 */
class ValidateOrderUseCase @Inject constructor(
    @ua.com.programmer.agentventa.di.CoroutineModule.IoDispatcher dispatcher: CoroutineDispatcher = Dispatchers.IO
) : SuspendUseCase<ValidateOrderUseCase.Params, Order>(dispatcher) {

    data class Params(
        val order: Order,
        val requireDeliveryDate: Boolean = false
    )

    override suspend fun execute(params: Params): Result<Order> {
        val order = params.order

        // Client is required
        if (order.clientGuid.isNullOrEmpty()) {
            return Result.Error(
                DomainException.ValidationError(FIELD_CLIENT, "Client is required")
            )
        }

        // Delivery date is required when the account option demands it
        if (params.requireDeliveryDate && order.deliveryDate.isEmpty()) {
            return Result.Error(
                DomainException.ValidationError(FIELD_DELIVERY_DATE, "Delivery date is required")
            )
        }

        // For fiscal orders, additional validation
        if (order.isFiscal == 1) {
            if (order.price <= 0.0) {
                return Result.Error(
                    DomainException.ValidationError("price", "Price must be greater than zero for fiscal orders")
                )
            }
            if (order.quantity <= 0.0) {
                return Result.Error(
                    DomainException.ValidationError("quantity", "Quantity must be greater than zero for fiscal orders")
                )
            }
            if (order.paymentType.isEmpty()) {
                return Result.Error(
                    DomainException.ValidationError("paymentType", "Payment type is required for fiscal orders")
                )
            }
        }

        return Result.Success(order)
    }

    companion object {
        const val FIELD_CLIENT = "client"
        const val FIELD_DELIVERY_DATE = "deliveryDate"
    }
}

/**
 * Use case for enabling edit mode on a processed order.
 */
class EnableOrderEditUseCase @Inject constructor(
    private val orderRepository: OrderRepository,
    @ua.com.programmer.agentventa.di.CoroutineModule.IoDispatcher dispatcher: CoroutineDispatcher = Dispatchers.IO
) : SuspendUseCase<Order, Order>(dispatcher) {

    override suspend fun execute(params: Order): Result<Order> {
        val editableOrder = params.copy(isProcessed = 0, isSent = 0)
        val saved = orderRepository.updateDocument(editableOrder)
        return if (saved) {
            Result.Success(editableOrder)
        } else {
            Result.Error(DomainException.DatabaseError("Failed to enable edit mode"))
        }
    }
}
