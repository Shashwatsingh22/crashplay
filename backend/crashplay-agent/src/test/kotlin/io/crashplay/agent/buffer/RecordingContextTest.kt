package io.crashplay.agent.buffer

import io.crashplay.agent.buffer.models.MethodEnterEvent
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Unit tests for [RecordingContext] thread-local lifecycle, nested scopes, and isolation.
 *
 * @author Shashwat Singh
 */
class RecordingContextTest {
  /**
   * Guarantees no thread-local recording state leaks across test cases.
   */
  @AfterEach
  fun tearDown() {
    RecordingContext.forceClear()
  }

  /**
   * Verifies inactive context returns null buffer, zero depth, and skips recording.
   */
  @Test
  fun `inactive context is a fast no-op`() {
    assertThat(RecordingContext.isActive()).isFalse()
    assertThat(RecordingContext.current()).isNull()
    assertThat(RecordingContext.depth()).isEqualTo(0)
    assertThat(RecordingContext.recordIfActive(sampleEvent("noop"))).isFalse()

    RecordingContext.clear()
    assertThat(RecordingContext.isActive()).isFalse()
    assertThat(RecordingContext.depth()).isEqualTo(0)
  }

  /**
   * Verifies start, recordIfActive, snapshot, and clear happy path.
   */
  @Test
  fun `start recordIfActive and clear manage single scope cleanly`() {
    val buffer = RecordingContext.start(maxBufferBytes = 4096, maxEvents = 10)
    val event = sampleEvent("processPendingInvoices")

    assertThat(RecordingContext.isActive()).isTrue()
    assertThat(RecordingContext.current()).isSameAs(buffer)
    assertThat(RecordingContext.depth()).isEqualTo(1)
    assertThat(RecordingContext.recordIfActive(event)).isTrue()
    assertThat(buffer.snapshot()).containsExactly(event)

    RecordingContext.clear()

    assertThat(RecordingContext.isActive()).isFalse()
    assertThat(RecordingContext.current()).isNull()
    assertThat(RecordingContext.depth()).isEqualTo(0)
    assertThat(buffer.snapshot()).isEmpty()
  }

  /**
   * Verifies nested scopes reuse the outermost buffer and only clear on outermost exit.
   */
  @Test
  fun `nested start reuses active buffer and only outermost clear cleans up`() {
    val outerBuffer = RecordingContext.start(maxBufferBytes = 2048, maxEvents = 20)
    val outerEvent = sampleEvent("outer")
    RecordingContext.recordIfActive(outerEvent)
    assertThat(RecordingContext.depth()).isEqualTo(1)

    val innerBuffer = RecordingContext.start(maxBufferBytes = 128, maxEvents = 2)
    val innerEvent = sampleEvent("inner")
    assertThat(innerBuffer).isSameAs(outerBuffer)
    assertThat(innerBuffer.maxBufferBytes).isEqualTo(2048)
    assertThat(innerBuffer.maxEvents).isEqualTo(20)
    assertThat(RecordingContext.depth()).isEqualTo(2)
    RecordingContext.recordIfActive(innerEvent)

    RecordingContext.clear()
    assertThat(RecordingContext.isActive()).isTrue()
    assertThat(RecordingContext.current()).isSameAs(outerBuffer)
    assertThat(RecordingContext.depth()).isEqualTo(1)
    assertThat(outerBuffer.snapshot()).containsExactly(outerEvent, innerEvent)

    RecordingContext.clear()
    assertThat(RecordingContext.isActive()).isFalse()
    assertThat(RecordingContext.current()).isNull()
    assertThat(RecordingContext.depth()).isEqualTo(0)
    assertThat(outerBuffer.snapshot()).isEmpty()
  }

  /**
   * Verifies `forceClear` immediately wipes active buffer and depth even when nested.
   */
  @Test
  fun `forceClear removes nested buffer unconditionally`() {
    val buffer = RecordingContext.start()
    RecordingContext.start()
    RecordingContext.recordIfActive(sampleEvent("nested"))
    assertThat(RecordingContext.depth()).isEqualTo(2)

    RecordingContext.forceClear()

    assertThat(RecordingContext.isActive()).isFalse()
    assertThat(RecordingContext.current()).isNull()
    assertThat(RecordingContext.depth()).isEqualTo(0)
    assertThat(buffer.snapshot()).isEmpty()
  }

  /**
   * Verifies distinct threads maintain completely isolated buffers.
   */
  @Test
  fun `buffers are isolated per thread`() {
    val mainBuffer = RecordingContext.start()
    val mainEvent = sampleEvent("mainThread")
    RecordingContext.recordIfActive(mainEvent)

    val otherThreadBufferRef = AtomicReference<FlightRecorderBuffer?>()
    val otherThreadEvent = sampleEvent("otherThread")
    val executor = Executors.newSingleThreadExecutor()
    val done = CountDownLatch(1)
    try {
      executor.submit {
        try {
          assertThat(RecordingContext.current()).isNull()
          val otherBuffer = RecordingContext.start()
          otherThreadBufferRef.set(otherBuffer)
          RecordingContext.recordIfActive(otherThreadEvent)
          assertThat(otherBuffer.snapshot()).containsExactly(otherThreadEvent)
          RecordingContext.clear()
          assertThat(RecordingContext.current()).isNull()
        } finally {
          done.countDown()
        }
      }
      assertThat(done.await(5, TimeUnit.SECONDS)).isTrue()
      assertThat(otherThreadBufferRef.get()).isNotSameAs(mainBuffer)
      assertThat(RecordingContext.current()).isSameAs(mainBuffer)
      assertThat(mainBuffer.snapshot()).containsExactly(mainEvent)
    } finally {
      executor.shutdownNow()
    }
  }

  /**
   * Creates a lightweight [MethodEnterEvent] for context tests.
   *
   * @param methodName method name label
   * @return constructed event
   */
  private fun sampleEvent(methodName: String): MethodEnterEvent {
    return MethodEnterEvent(
      className = "com.acme.OrderService",
      methodName = methodName,
      argsSummary = "[]",
      thisBeforeSummary = "{}",
      estimatedBytes = 64
    )
  }
}
