package io.crashplay.replay.stub

import io.crashplay.replay.fixture.Discount
import io.crashplay.replay.fixture.DiscountRepository
import io.crashplay.replay.fixture.FinalHelper
import io.crashplay.replay.fixture.PricingClient
import io.crashplay.replay.model.ExceptionDetails
import io.crashplay.replay.model.TimelineEvent
import io.crashplay.replay.model.TimelineEventKind
import io.crashplay.replay.model.TypedValue
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/**
 * Unit tests verifying [StubCallDispatcher] and [StubInvocationHandler] ByteBuddy stub behavior.
 *
 * @author Shashwat Singh
 */
class StubInvocationHandlerTest {

  /**
   * Verifies recorded list returns are converted into real typed [Discount] instances
   * and JSON integer values match runtime `Long` arguments.
   */
  @Test
  fun `replays typed return value and handles int to long argument widening`() {
    val recorded = listOf(
      TimelineEvent(
        seq = 2,
        kind = TimelineEventKind.DEPENDENCY_CALL,
        beanClass = DiscountRepository::class.java.name,
        methodName = "findActiveDiscounts",
        args = listOf(
          TypedValue("java.util.List", listOf(101)),
          TypedValue("java.lang.Long", 5)
        ),
        returnValue = TypedValue(
          "java.util.ArrayList",
          listOf(mapOf("id" to 7, "code" to "SAVE10", "amountCents" to 1000))
        )
      )
    )
    val dispatcher = StubCallDispatcher(recorded)
    val stub = StubInvocationHandler.createStub(DiscountRepository::class.java, dispatcher)

    // Object utility methods must not consume the recorded call.
    assertThat(stub.toString()).contains("CrashPlayStub")
    assertThat(stub.hashCode()).isNotEqualTo(0)
    assertThat(stub == stub).isTrue()

    val result = stub.findActiveDiscounts(listOf(101L), 5L)

    assertThat(result).containsExactly(Discount(id = 7L, code = "SAVE10", amountCents = 1000L))
    assertThat(dispatcher.invokedCallCount).isEqualTo(1)
  }

  /**
   * Verifies concrete open classes can be stubbed with ByteBuddy without invoking constructors.
   */
  @Test
  fun `creates stub proxy for open class collaborator`() {
    val recorded = listOf(
      TimelineEvent(
        seq = 1,
        kind = TimelineEventKind.DEPENDENCY_CALL,
        beanClass = PricingClient::class.java.name,
        methodName = "fetchSubtotalCents",
        args = listOf(TypedValue("java.lang.Long", 42)),
        returnValue = TypedValue("java.lang.Long", 5000)
      )
    )
    val stub = StubInvocationHandler.createStub(PricingClient::class.java, recorded)

    assertThat(stub.fetchSubtotalCents(42L)).isEqualTo(5000L)
  }

  /**
   * Verifies recorded exceptions are rethrown during replay when matched.
   */
  @Test
  fun `rethrows recorded dependency exception`() {
    val recorded = listOf(
      TimelineEvent(
        seq = 1,
        kind = TimelineEventKind.DEPENDENCY_CALL,
        beanClass = PricingClient::class.java.name,
        methodName = "fetchSubtotalCents",
        args = listOf(TypedValue("java.lang.Long", 42)),
        threwException = ExceptionDetails(
          type = IllegalStateException::class.java.name,
          message = "Pricing backend timed out"
        )
      )
    )
    val stub = StubInvocationHandler.createStub(PricingClient::class.java, recorded)

    assertThatThrownBy { stub.fetchSubtotalCents(42L) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("Pricing backend timed out")
  }

  /**
   * Verifies argument mismatches throw [StubMissDiffException] with full diagnostic fields.
   */
  @Test
  fun `throws StubMissDiffException on argument mismatch`() {
    val recorded = listOf(
      TimelineEvent(
        seq = 2,
        kind = TimelineEventKind.DEPENDENCY_CALL,
        beanClass = DiscountRepository::class.java.name,
        methodName = "findActiveDiscounts",
        args = listOf(
          TypedValue("java.util.List", listOf(101)),
          TypedValue("java.lang.Long", 5)
        ),
        returnValue = TypedValue("java.util.ArrayList", emptyList<Any>())
      )
    )
    val stub = StubInvocationHandler.createStub(DiscountRepository::class.java, recorded)

    assertThatThrownBy { stub.findActiveDiscounts(listOf(901L, 902L), 5L) }
      .isInstanceOfSatisfying(StubMissDiffException::class.java) { ex ->
        assertThat(ex.sequence).isEqualTo(2)
        assertThat(ex.expectedBean).isEqualTo(DiscountRepository::class.java.name)
        assertThat(ex.expectedMethod).isEqualTo("findActiveDiscounts")
        assertThat(ex.expectedArgs).isEqualTo(listOf(listOf(101L), 5L))
        assertThat(ex.actualArgs).isEqualTo(listOf(listOf(901L, 902L), 5L))
        assertThat(ex.reason).isEqualTo("ARGUMENT_MISMATCH")
      }
  }

  /**
   * Verifies calling a stub after all recorded events are exhausted throws `UNEXPECTED_CALL`.
   */
  @Test
  fun `throws StubMissDiffException on unexpected extra call`() {
    val stub = StubInvocationHandler.createStub(PricingClient::class.java, emptyList())

    assertThatThrownBy { stub.fetchSubtotalCents(99L) }
      .isInstanceOfSatisfying(StubMissDiffException::class.java) { ex ->
        assertThat(ex.reason).isEqualTo("UNEXPECTED_CALL")
        assertThat(ex.actualBean).isEqualTo(PricingClient::class.java.name)
        assertThat(ex.actualMethod).isEqualTo("fetchSubtotalCents")
        assertThat(ex.actualArgs).isEqualTo(listOf(99L))
      }
  }

  /**
   * Verifies invoking the wrong collaborator method throws `METHOD_MISMATCH`.
   */
  @Test
  fun `throws StubMissDiffException on method mismatch`() {
    val recorded = listOf(
      TimelineEvent(
        seq = 1,
        kind = TimelineEventKind.DEPENDENCY_CALL,
        beanClass = DiscountRepository::class.java.name,
        methodName = "findActiveDiscounts",
        args = emptyList()
      )
    )
    val stub = StubInvocationHandler.createStub(PricingClient::class.java, recorded)

    assertThatThrownBy { stub.fetchSubtotalCents(10L) }
      .isInstanceOfSatisfying(StubMissDiffException::class.java) { ex ->
        assertThat(ex.reason).isEqualTo("METHOD_MISMATCH")
        assertThat(ex.sequence).isEqualTo(1)
        assertThat(ex.expectedBean).isEqualTo(DiscountRepository::class.java.name)
        assertThat(ex.actualBean).isEqualTo(PricingClient::class.java.name)
      }
  }

  /**
   * Verifies final classes cannot be wrapped with ByteBuddy subclass stubs.
   */
  @Test
  fun `rejects final class stubbing`() {
    assertThatThrownBy { StubInvocationHandler.createStub(FinalHelper::class.java, emptyList()) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("non-subclassable")
  }
}
