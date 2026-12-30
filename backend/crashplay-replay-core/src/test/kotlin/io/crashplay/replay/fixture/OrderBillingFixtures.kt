package io.crashplay.replay.fixture

/**
 * Sample shipping address value used across replay-core unit tests.
 *
 * @author Shashwat Singh
 */
data class ShippingAddress(
  val id: Long?
)

/**
 * Sample order payload passed to [OrderBillingService.generateOrderInvoice].
 *
 * @author Shashwat Singh
 */
data class Order(
  val id: Long,
  val tierId: Long,
  val shippingAddress: ShippingAddress?
)

/**
 * Sample discount entity returned by [DiscountRepository].
 *
 * @author Shashwat Singh
 */
data class Discount(
  val id: Long,
  val code: String,
  val amountCents: Long
) {

  /**
   * Applies this discount to an invoice subtotal.
   *
   * @param invoice target invoice to discount
   * @return updated invoice with discount applied
   */
  fun applyTo(invoice: Invoice): Invoice =
    invoice.copy(
      discountCode = code,
      totalCents = (invoice.subtotalCents - amountCents).coerceAtLeast(0L)
    )
}

/**
 * Sample invoice result produced by [OrderBillingService].
 *
 * @author Shashwat Singh
 */
data class Invoice(
  val orderId: Long,
  val subtotalCents: Long,
  val discountCode: String? = null,
  val totalCents: Long = subtotalCents
)

/**
 * Sample Spring Data-style repository interface stubbed during replay.
 *
 * @author Shashwat Singh
 */
interface DiscountRepository {

  /**
   * Finds active discounts matching the supplied identifier list and customer tier.
   *
   * @param ids profile or address identifiers used for discount lookup
   * @param tierId customer tier identifier
   * @return matching active discounts
   */
  fun findActiveDiscounts(ids: List<Long>, tierId: Long): List<Discount>
}

/**
 * Open collaborator class used to verify ByteBuddy class-based stubbing.
 *
 * @author Shashwat Singh
 */
open class PricingClient {

  /**
   * Returns the order subtotal in cents.
   *
   * @param orderId order identifier
   * @return subtotal in cents
   */
  open fun fetchSubtotalCents(orderId: Long): Long {
    throw IllegalStateException("Real PricingClient must never execute during replay")
  }
}

/**
 * Final collaborator class used to verify graceful non-stubbable handling.
 *
 * @author Shashwat Singh
 */
class FinalHelper(
  val tag: String
)

/**
 * Base class carrying mutable state used to verify superclass field hydration.
 *
 * @author Shashwat Singh
 */
abstract class BaseBillingService {
  var lookupIds: List<Long> = emptyList()
}

/**
 * Generic buggy service modeled after `docs/01` that fails with NPE when `lookupIds`
 * causes `findActiveDiscounts` to return an empty list.
 *
 * @author Shashwat Singh
 */
class OrderBillingService(
  private val discountRepository: DiscountRepository,
  private val pricingClient: PricingClient
) : BaseBillingService() {
  var billingProfileIds: List<Long> = emptyList()
  var optionalHelper: FinalHelper? = null

  init {
    throw IllegalStateException("Spring context required! Constructor must be bypassed by Objenesis")
  }

  /**
   * Generates an invoice for the given order, reproducing the Line 120 -> Line 175 bug.
   *
   * @param order order to invoice
   * @return generated invoice
   */
  fun generateOrderInvoice(order: Order): Invoice {
    this.lookupIds = listOf(order.shippingAddress!!.id!!)
    val discounts = discountRepository.findActiveDiscounts(this.lookupIds, order.tierId)
    val primaryDiscount = discounts.firstOrNull()
    val invoice = Invoice(orderId = order.id, subtotalCents = pricingClient.fetchSubtotalCents(order.id))
    return primaryDiscount!!.applyTo(invoice)
  }

  /**
   * Private helper method used to verify private target invocation during replay.
   *
   * @param order order to compute invoice for
   * @return discounted invoice
   */
  private fun computeDiscountedInvoice(order: Order): Invoice {
    val discounts = discountRepository.findActiveDiscounts(this.billingProfileIds, order.tierId)
    val subtotal = pricingClient.fetchSubtotalCents(order.id)
    val invoice = Invoice(orderId = order.id, subtotalCents = subtotal)
    return discounts.first().applyTo(invoice)
  }
}

/**
 * Patched version of [OrderBillingService] that passes `billingProfileIds` instead of
 * `shippingAddress.id`, triggering `StubMissDiffException` when replayed against the old snapshot.
 *
 * @author Shashwat Singh
 */
class FixedOrderBillingService(
  private val discountRepository: DiscountRepository,
  private val pricingClient: PricingClient
) : BaseBillingService() {
  var billingProfileIds: List<Long> = emptyList()

  init {
    throw IllegalStateException("Spring context required! Constructor must be bypassed by Objenesis")
  }

  /**
   * Generates an invoice using `billingProfileIds` for discount lookup.
   *
   * @param order order to invoice
   * @return generated invoice
   */
  fun generateOrderInvoice(order: Order): Invoice {
    val discounts = discountRepository.findActiveDiscounts(this.billingProfileIds, order.tierId)
    val primaryDiscount = discounts.firstOrNull()
    val invoice = Invoice(orderId = order.id, subtotalCents = pricingClient.fetchSubtotalCents(order.id))
    return primaryDiscount!!.applyTo(invoice)
  }
}
