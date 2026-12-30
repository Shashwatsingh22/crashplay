package io.crashplay.agent.buffer

import io.crashplay.agent.buffer.models.DependencyCallEvent
import io.crashplay.agent.buffer.models.MethodEnterEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Unit tests verifying [CoroutineRecordingElement] propagates [FlightRecorderBuffer]
 * across Kotlin Coroutine thread hops and restores thread-local state safely.
 *
 * @author Shashwat Singh
 */
class CoroutineRecordingElementTest {
  /**
   * Guarantees no thread-local recording state leaks across test cases.
   */
  @AfterEach
  fun tearDown() {
    RecordingContext.forceClear()
  }

  /**
   * Verifies the active buffer hops across distinct worker threads and cleans up on worker threads.
   */
  @Test
  fun `preserves active buffer across distinct dispatcher thread hops`() {
    val executorA = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "cp-worker-a") }
    val executorB = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "cp-worker-b") }
    val dispatcherA = executorA.asCoroutineDispatcher()
    val dispatcherB = executorB.asCoroutineDispatcher()
    try {
      val buffer = RecordingContext.start(maxBufferBytes = 4096, maxEvents = 10)
      val enterEvent = sampleMethodEnter("entry")
      val callA = sampleDependencyCall(seq = 1, methodName = "loadFromA")
      val callB = sampleDependencyCall(seq = 2, methodName = "loadFromB")
      RecordingContext.recordIfActive(enterEvent)

      val threadA = AtomicReference<String>()
      val threadB = AtomicReference<String>()

      runBlocking(CoroutineRecordingElement()) {
        withContext(dispatcherA) {
          threadA.set(Thread.currentThread().name)
          assertThat(RecordingContext.current()).isSameAs(buffer)
          assertThat(RecordingContext.recordIfActive(callA)).isTrue()
        }
        withContext(dispatcherB) {
          threadB.set(Thread.currentThread().name)
          assertThat(RecordingContext.current()).isSameAs(buffer)
          assertThat(RecordingContext.recordIfActive(callB)).isTrue()
        }
      }

      assertThat(threadA.get()).startsWith("cp-worker-a")
      assertThat(threadB.get()).startsWith("cp-worker-b")
      assertThat(buffer.snapshot()).containsExactly(enterEvent, callA, callB)

      val leakedOnA = executorA.submit<FlightRecorderBuffer?> { RecordingContext.current() }.get()
      val leakedOnB = executorB.submit<FlightRecorderBuffer?> { RecordingContext.current() }.get()
      assertThat(leakedOnA).isNull()
      assertThat(leakedOnB).isNull()

      RecordingContext.clear()
      assertThat(RecordingContext.current()).isNull()
    } finally {
      dispatcherA.close()
      dispatcherB.close()
      executorA.shutdownNow()
      executorB.shutdownNow()
    }
  }

  /**
   * Verifies propagation works with `Dispatchers.Default` across multiple hops.
   */
  @Test
  fun `preserves active buffer on Dispatchers Default`() {
    val buffer = RecordingContext.start(maxBufferBytes = 4096, maxEvents = 20)
    val events = (1..5).map { seq -> sampleDependencyCall(seq = seq, methodName = "step$seq") }

    runBlocking {
      withContext(Dispatchers.Default + CoroutineRecordingElement(buffer)) {
        for (event in events) {
          withContext(Dispatchers.Default) {
            assertThat(RecordingContext.current()).isSameAs(buffer)
            assertThat(RecordingContext.recordIfActive(event)).isTrue()
          }
        }
      }
    }

    assertThat(buffer.snapshot()).containsExactlyElementsOf(events)
    assertThat(RecordingContext.current()).isSameAs(buffer)
    assertThat(RecordingContext.depth()).isEqualTo(1)
  }

  /**
   * Verifies switching coroutine elements restores both the prior buffer and its nested depth.
   */
  @Test
  fun `restores previous buffer and nested depth after coroutine element exits`() {
    val outerBuffer = RecordingContext.start()
    RecordingContext.start()
    assertThat(RecordingContext.depth()).isEqualTo(2)

    val tempBuffer = FlightRecorderBuffer(maxBufferBytes = 1024, maxEvents = 5)
    runBlocking {
      withContext(CoroutineRecordingElement(tempBuffer)) {
        assertThat(RecordingContext.current()).isSameAs(tempBuffer)
        assertThat(RecordingContext.depth()).isEqualTo(1)
        RecordingContext.recordIfActive(sampleMethodEnter("temp"))
      }

      assertThat(RecordingContext.current()).isSameAs(outerBuffer)
      assertThat(RecordingContext.depth()).isEqualTo(2)

      withContext(CoroutineRecordingElement(null)) {
        assertThat(RecordingContext.current()).isNull()
        assertThat(RecordingContext.depth()).isEqualTo(0)
      }

      assertThat(RecordingContext.current()).isSameAs(outerBuffer)
      assertThat(RecordingContext.depth()).isEqualTo(2)
    }

    assertThat(tempBuffer.size).isEqualTo(1)
    assertThat(outerBuffer.size).isEqualTo(0)
  }

  /**
   * Creates a lightweight [MethodEnterEvent] for coroutine tests.
   *
   * @param methodName method name label
   * @return constructed event
   */
  private fun sampleMethodEnter(methodName: String): MethodEnterEvent {
    return MethodEnterEvent(
      className = "com.acme.AsyncOrderService",
      methodName = methodName,
      argsSummary = "[]",
      thisBeforeSummary = "{}",
      estimatedBytes = 64
    )
  }

  /**
   * Creates a lightweight [DependencyCallEvent] for coroutine tests.
   *
   * @param seq sequence identifier
   * @param methodName dependency method name
   * @return constructed event
   */
  private fun sampleDependencyCall(seq: Int, methodName: String): DependencyCallEvent {
    return DependencyCallEvent(
      sequence = seq,
      beanClass = "com.acme.OrderRepository",
      methodName = methodName,
      argsSummary = "[$seq]",
      returnSummary = "{ok=true}",
      errorSummary = null,
      durationMicros = 100L,
      estimatedBytes = 80
    )
  }
}
