package io.crashplay.agent.buffer

import io.crashplay.agent.buffer.models.DependencyCallEvent
import io.crashplay.agent.buffer.models.ExceptionThrownEvent
import io.crashplay.agent.buffer.models.FlightEvent
import io.crashplay.agent.buffer.models.MethodEnterEvent
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Unit tests for [FlightRecorderBuffer] ring eviction, immutability, oversized events, and fail-open behavior.
 *
 * @author Shashwat Singh
 */
class FlightRecorderBufferTest {
  /**
   * Verifies record, immutable snapshot copy, and clear happy path across all [FlightEvent] subtypes.
   */
  @Test
  fun `record snapshot and clear follow FIFO happy path with immutable snapshot copy`() {
    val buffer = FlightRecorderBuffer(maxBufferBytes = 1024, maxEvents = 10)
    val enter = MethodEnterEvent(
      className = "com.acme.OrderService",
      methodName = "generateOrderInvoice",
      argsSummary = "[orderId=42]",
      thisBeforeSummary = "{taxRate=0.18}",
      estimatedBytes = 100,
      timestampNanos = 1L
    )
    val call = DependencyCallEvent(
      sequence = 1,
      beanClass = "com.acme.DiscountRepository",
      methodName = "findActiveDiscounts",
      argsSummary = "[42]",
      returnSummary = "[]",
      errorSummary = null,
      durationMicros = 250L,
      estimatedBytes = 150,
      timestampNanos = 2L
    )
    val ex = ExceptionThrownEvent(
      exceptionType = "java.lang.NullPointerException",
      message = "discount was null",
      stackFrames = listOf("com.acme.OrderService.generateOrderInvoice(OrderService.kt:175)"),
      estimatedBytes = 120,
      timestampNanos = 3L
    )

    assertThat(buffer.record(enter)).isTrue()
    assertThat(buffer.record(call)).isTrue()
    assertThat(buffer.record(ex)).isTrue()

    assertThat(buffer.size).isEqualTo(3)
    assertThat(buffer.usedBytes).isEqualTo(370)
    assertThat(buffer.evictedCount).isEqualTo(0L)
    assertThat(buffer.droppedOversizedCount).isEqualTo(0L)

    val snapshot = buffer.snapshot()
    assertThat(snapshot).containsExactly(enter, call, ex)
    assertThatThrownBy { (snapshot as MutableList<FlightEvent>).clear() }
      .isInstanceOf(UnsupportedOperationException::class.java)

    buffer.clear()

    assertThat(buffer.size).isEqualTo(0)
    assertThat(buffer.usedBytes).isEqualTo(0)
    assertThat(buffer.evictedCount).isEqualTo(0L)
    assertThat(buffer.droppedOversizedCount).isEqualTo(0L)
    assertThat(buffer.snapshot()).isEmpty()
    assertThat(snapshot).containsExactly(enter, call, ex)
  }

  /**
   * Verifies oldest events are evicted in FIFO order when `maxEvents` is exceeded.
   */
  @Test
  fun `evicts oldest events in FIFO order when maxEvents is reached`() {
    val buffer = FlightRecorderBuffer(maxBufferBytes = 10_000, maxEvents = 3)
    val events = (1..5).map { seq -> sampleDependencyEvent(seq = seq, estimatedBytes = 100) }

    events.forEach { assertThat(buffer.record(it)).isTrue() }

    assertThat(buffer.size).isEqualTo(3)
    assertThat(buffer.usedBytes).isEqualTo(300)
    assertThat(buffer.evictedCount).isEqualTo(2L)
    assertThat(buffer.snapshot()).containsExactly(events[2], events[3], events[4])
  }

  /**
   * Verifies oldest events are evicted in FIFO order when `maxBufferBytes` is exceeded before `maxEvents`.
   */
  @Test
  fun `evicts oldest events in FIFO order when maxBufferBytes budget is exceeded`() {
    val buffer = FlightRecorderBuffer(maxBufferBytes = 250, maxEvents = 10)
    val e1 = sampleDependencyEvent(seq = 1, estimatedBytes = 100)
    val e2 = sampleDependencyEvent(seq = 2, estimatedBytes = 100)
    val e3 = sampleDependencyEvent(seq = 3, estimatedBytes = 120)

    assertThat(buffer.record(e1)).isTrue()
    assertThat(buffer.record(e2)).isTrue()
    assertThat(buffer.usedBytes).isEqualTo(200)

    assertThat(buffer.record(e3)).isTrue()

    assertThat(buffer.size).isEqualTo(2)
    assertThat(buffer.usedBytes).isEqualTo(220)
    assertThat(buffer.evictedCount).isEqualTo(1L)
    assertThat(buffer.snapshot()).containsExactly(e2, e3)
  }

  /**
   * Verifies oversized events are dropped fail-open without crashing, corrupting bytes, or evicting healthy events.
   */
  @Test
  fun `drops oversized single event fail-open without evicting or corrupting existing buffer`() {
    val buffer = FlightRecorderBuffer(maxBufferBytes = 200, maxEvents = 5)
    val healthy1 = sampleDependencyEvent(seq = 1, estimatedBytes = 80)
    val oversized = sampleDependencyEvent(seq = 2, estimatedBytes = 201)
    val healthy2 = sampleDependencyEvent(seq = 3, estimatedBytes = 90)

    assertThat(buffer.record(healthy1)).isTrue()
    assertThat(buffer.record(oversized)).isFalse()

    assertThat(buffer.size).isEqualTo(1)
    assertThat(buffer.usedBytes).isEqualTo(80)
    assertThat(buffer.evictedCount).isEqualTo(0L)
    assertThat(buffer.droppedOversizedCount).isEqualTo(1L)
    assertThat(buffer.snapshot()).containsExactly(healthy1)

    assertThat(buffer.record(healthy2)).isTrue()
    assertThat(buffer.usedBytes).isEqualTo(170)
    assertThat(buffer.snapshot()).containsExactly(healthy1, healthy2)
  }

  /**
   * Verifies invalid negative limits and negative event byte estimates are handled fail-open.
   */
  @Test
  fun `handles invalid negative limits and negative estimatedBytes without throwing`() {
    val zeroBuffer = FlightRecorderBuffer(maxBufferBytes = -50, maxEvents = -10)
    assertThat(zeroBuffer.maxBufferBytes).isEqualTo(0)
    assertThat(zeroBuffer.maxEvents).isEqualTo(0)
    assertThat(zeroBuffer.record(sampleDependencyEvent(seq = 1, estimatedBytes = 10))).isFalse()
    assertThat(zeroBuffer.snapshot()).isEmpty()
    assertThat(zeroBuffer.usedBytes).isEqualTo(0)

    val normalBuffer = FlightRecorderBuffer(maxBufferBytes = 100, maxEvents = 5)
    val negativeBytesEvent = sampleDependencyEvent(seq = 1, estimatedBytes = -40)
    assertThat(normalBuffer.record(negativeBytesEvent)).isTrue()
    assertThat(normalBuffer.usedBytes).isEqualTo(0)
    assertThat(normalBuffer.size).isEqualTo(1)
  }

  /**
   * Verifies default event byte estimation produces positive values for all event subtypes.
   */
  @Test
  fun `default estimatedBytes helpers produce positive estimates`() {
    val enter = MethodEnterEvent("Cls", "fn", "[]", "{}")
    val call = DependencyCallEvent(1, "Repo", "find", "[1]", "[ok]", null, 10L)
    val error = ExceptionThrownEvent("RuntimeException", "boom", listOf("frame1"))

    assertThat(enter.estimatedBytes).isGreaterThan(0)
    assertThat(call.estimatedBytes).isGreaterThan(0)
    assertThat(error.estimatedBytes).isGreaterThan(0)
  }

  /**
   * Verifies concurrent writes and snapshots preserve buffer size and byte-budget invariants.
   */
  @Test
  fun `maintains invariants under concurrent record and snapshot calls`() {
    val buffer = FlightRecorderBuffer(maxBufferBytes = 500, maxEvents = 5)
    val pool = Executors.newFixedThreadPool(4)
    val latch = CountDownLatch(4)
    try {
      repeat(4) { worker ->
        pool.submit {
          try {
            repeat(100) { i ->
              buffer.record(sampleDependencyEvent(seq = worker * 1000 + i, estimatedBytes = 80))
              val snap = buffer.snapshot()
              assertThat(snap.size).isLessThanOrEqualTo(5)
            }
          } finally {
            latch.countDown()
          }
        }
      }
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue()
      assertThat(buffer.size).isLessThanOrEqualTo(5)
      assertThat(buffer.usedBytes).isLessThanOrEqualTo(500)
      assertThat(buffer.evictedCount).isEqualTo(395L)
    } finally {
      pool.shutdownNow()
    }
  }

  /**
   * Creates a [DependencyCallEvent] with deterministic size and sequence number for assertions.
   *
   * @param seq sequence identifier
   * @param estimatedBytes explicit estimated byte footprint
   * @return constructed test event
   */
  private fun sampleDependencyEvent(seq: Int, estimatedBytes: Int): DependencyCallEvent {
    return DependencyCallEvent(
      sequence = seq,
      beanClass = "com.acme.Repo",
      methodName = "findById",
      argsSummary = "[$seq]",
      returnSummary = "{id=$seq}",
      errorSummary = null,
      durationMicros = 50L,
      estimatedBytes = estimatedBytes,
      timestampNanos = seq.toLong()
    )
  }
}
