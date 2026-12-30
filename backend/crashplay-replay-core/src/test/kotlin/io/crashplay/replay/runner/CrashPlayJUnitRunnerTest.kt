package io.crashplay.replay.runner

import io.crashplay.replay.fixture.DiscountRepository
import io.crashplay.replay.fixture.FixedOrderBillingService
import io.crashplay.replay.fixture.Invoice
import io.crashplay.replay.fixture.OrderBillingService
import io.crashplay.replay.loader.SnapshotLoadException
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * End-to-end replay tests for [CrashPlayJUnitRunner] simulating the `OrderBillingService`
 * crash scenario described in `docs/01` and `docs/09`.
 *
 * @author Shashwat Singh
 */
class CrashPlayJUnitRunnerTest {
  private val runner = CrashPlayJUnitRunner()

  /**
   * Builds a `snapshot-v1.json` fixture representing the `OrderBillingService` Line 175 NPE.
   *
   * @param methodName target method name to invoke
   * @param recordedDiscountIds recorded IDs passed to `findActiveDiscounts`
   * @param recordedDiscountsJson JSON array returned by `findActiveDiscounts`
   * @return snapshot JSON string
   */
  private fun orderBillingSnapshotJson(
    methodName: String = "generateOrderInvoice",
    recordedDiscountIds: String = "[101]",
    recordedDiscountsJson: String = "[]"
  ): String = """
    {
      "schemaVersion": "1.0",
      "snapshotId": "01JXYZORDER42",
      "environment": "production",
      "service": "checkout-api",
      "gitCommitSha": "a1b2c3d4e5f6",
      "occurredAt": "2026-12-28T11:30:00.123Z",
      "tags": {
        "customerId": "CUST_9981"
      },
      "exception": {
        "type": "java.lang.NullPointerException",
        "message": "primaryDiscount is null",
        "className": "io.crashplay.replay.fixture.OrderBillingService",
        "methodName": "$methodName",
        "fileName": "OrderBillingService.kt",
        "lineNumber": 175,
        "stackTrace": [
          "io.crashplay.replay.fixture.OrderBillingService.$methodName(OrderBillingService.kt:175)"
        ]
      },
      "invocation": {
        "className": "io.crashplay.replay.fixture.OrderBillingService",
        "methodName": "$methodName",
        "descriptor": "(Lio/crashplay/replay/fixture/Order;)Lio/crashplay/replay/fixture/Invoice;",
        "thisBefore": {
          "__type": "io.crashplay.replay.fixture.OrderBillingService",
          "fields": {
            "lookupIds": { "__type": "java.util.List", "value": [] },
            "billingProfileIds": { "__type": "java.util.List", "value": [901, 902] }
          }
        },
        "args": [
          {
            "index": 0,
            "name": "order",
            "type": "io.crashplay.replay.fixture.Order",
            "value": {
              "id": 42,
              "tierId": 5,
              "shippingAddress": {
                "id": 101
              }
            }
          }
        ]
      },
      "timelineEvents": [
        {
          "seq": 1,
          "kind": "METHOD_ENTER",
          "className": "OrderBillingService",
          "methodName": "$methodName",
          "timestampOffsetMs": 0
        },
        {
          "seq": 2,
          "kind": "DEPENDENCY_CALL",
          "boundary": "JPA_REPOSITORY",
          "beanClass": "io.crashplay.replay.fixture.DiscountRepository",
          "methodName": "findActiveDiscounts",
          "args": [
            { "type": "java.util.List", "value": $recordedDiscountIds },
            { "type": "java.lang.Long", "value": 5 }
          ],
          "returnValue": { "type": "java.util.ArrayList", "value": $recordedDiscountsJson },
          "threwException": null,
          "durationMs": 12,
          "timestampOffsetMs": 4
        },
        {
          "seq": 3,
          "kind": "DEPENDENCY_CALL",
          "boundary": "HTTP_CLIENT",
          "beanClass": "io.crashplay.replay.fixture.PricingClient",
          "methodName": "fetchSubtotalCents",
          "args": [
            { "type": "java.lang.Long", "value": 42 }
          ],
          "returnValue": { "type": "java.lang.Long", "value": 10000 },
          "threwException": null,
          "durationMs": 8,
          "timestampOffsetMs": 12
        }
      ]
    }
  """.trimIndent()

  /**
   * Verifies the buggy `OrderBillingService` is hydrated without running its constructor,
   * replays the recorded empty discount list, and reproduces the target [NullPointerException].
   */
  @Test
  fun `replays recorded findActiveDiscounts and reproduces target NPE without Spring`() {
    val result = runner.replay(orderBillingSnapshotJson(), OrderBillingService::class.java)

    assertThat(result.isException).isTrue()
    assertThat(result.status).isEqualTo(ReplayStatus.THREW_EXCEPTION)
    assertThat(result.exception).isInstanceOf(NullPointerException::class.java)
    assertThat(result.stubMissDiff).isNull()
    assertThat(result.invokedStubCount).isEqualTo(2)
  }

  /**
   * Verifies the fixed `OrderBillingService` passing `billingProfileIds` instead of
   * `shippingAddress.id` triggers `STUB_MISS_DIFF` reporting expected vs actual arguments.
   */
  @Test
  fun `reports StubMissDiffException when fixed service passes different discount ids`() {
    val result = runner.replay(orderBillingSnapshotJson(), FixedOrderBillingService::class.java)

    assertThat(result.isStubMiss).isTrue()
    assertThat(result.status).isEqualTo(ReplayStatus.STUB_MISS_DIFF)
    assertThat(result.invokedStubCount).isEqualTo(0)
    assertThat(result.stubMissDiff).isNotNull
    val diff = result.stubMissDiff!!
    assertThat(diff.sequence).isEqualTo(2)
    assertThat(diff.expectedBean).isEqualTo(DiscountRepository::class.java.name)
    assertThat(diff.expectedMethod).isEqualTo("findActiveDiscounts")
    assertThat(diff.expectedArgs).isEqualTo(listOf(listOf(101L), 5L))
    assertThat(diff.actualArgs).isEqualTo(listOf(listOf(901L, 902L), 5L))
  }

  /**
   * Verifies a snapshot with non-empty discounts replays cleanly and returns the computed [Invoice].
   */
  @Test
  fun `replays successful invocation with typed return value`() {
    val json = orderBillingSnapshotJson(
      recordedDiscountIds = "[101]",
      recordedDiscountsJson = "[{\"id\": 9, \"code\": \"LOYALTY20\", \"amountCents\": 2000}]"
    )

    val result = runner.replay(json, OrderBillingService::class.java)

    assertThat(result.isSuccess).isTrue()
    assertThat(result.status).isEqualTo(ReplayStatus.SUCCEEDED)
    assertThat(result.invokedStubCount).isEqualTo(2)
    assertThat(result.returnValue).isEqualTo(
      Invoice(
        orderId = 42L,
        subtotalCents = 10000L,
        discountCode = "LOYALTY20",
        totalCents = 8000L
      )
    )
  }

  /**
   * Verifies private target methods on hydrated services can be invoked during replay.
   */
  @Test
  fun `replays private target method`() {
    val json = orderBillingSnapshotJson(
      methodName = "computeDiscountedInvoice",
      recordedDiscountIds = "[901, 902]",
      recordedDiscountsJson = "[{\"id\": 3, \"code\": \"PROFILE15\", \"amountCents\": 1500}]"
    )

    val result = runner.replay(json, OrderBillingService::class.java)

    assertThat(result.isSuccess).isTrue()
    assertThat(result.returnValue).isEqualTo(
      Invoice(
        orderId = 42L,
        subtotalCents = 10000L,
        discountCode = "PROFILE15",
        totalCents = 8500L
      )
    )
  }

  /**
   * Verifies corrupt snapshot JSON fails cleanly with [SnapshotLoadException].
   */
  @Test
  fun `throws SnapshotLoadException for corrupt json`() {
    assertThatThrownBy { runner.replay("{corrupt-json", OrderBillingService::class.java) }
      .isInstanceOf(SnapshotLoadException::class.java)
  }
}
