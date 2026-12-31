package io.crashplay.agent

import io.crashplay.agent.hook.RecordingHook
import io.crashplay.agent.hook.RecordingHookRegistry
import io.crashplay.annotations.CrashPlay
import net.bytebuddy.agent.ByteBuddyAgent
import net.bytebuddy.agent.builder.AgentBuilder
import net.bytebuddy.agent.builder.ResettableClassFileTransformer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

/**
 * Integration-style unit tests attaching [CrashPlayAgent] via [ByteBuddyAgent] to verify
 * real bytecode interception of `@CrashPlay` methods, private `this.` calls, exceptions,
 * repository dependency calls, and fail-open behavior.
 *
 * @author Shashwat Singh
 */
class CrashPlayAgentTest {
  companion object {
    private lateinit var transformer: ResettableClassFileTransformer
    private val instrumentation = ByteBuddyAgent.install()

    /**
     * Installs CrashPlay ByteBuddy transformers once for all sample fixture classes.
     */
    @BeforeAll
    @JvmStatic
    fun installAgent() {
      transformer = CrashPlayAgent.install(
        instrumentation = instrumentation,
        repositoryTypeName = FakeRepositoryMarker::class.java.name,
        myBatisMapperProxyTypeName = FakeMyBatisMapperProxy::class.java.name
      )
    }

    /**
     * Removes CrashPlay ByteBuddy transformers after test suite completes.
     */
    @AfterAll
    @JvmStatic
    fun uninstallAgent() {
      transformer.reset(instrumentation, AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
    }
  }

  /**
   * Resets the registered hook after each test case to guarantee test isolation.
   */
  @AfterEach
  fun tearDown() {
    RecordingHookRegistry.reset()
  }

  /**
   * Verifies method-level `@CrashPlay` intercepts only the annotated method and reads `maxBufferBytes`.
   */
  @Test
  fun `method-level CrashPlay intercepts annotated method and passes maxBufferBytes`() {
    val recorder = CapturingHook(active = true)
    RecordingHookRegistry.register(recorder)
    val service = MethodAnnotatedSampleService()

    val result = service.computeInvoice(orderId = 42)
    val untouched = service.unannotatedHelper(value = "hi")

    assertThat(result).isEqualTo("INV-42")
    assertThat(untouched).isEqualTo("hi!")
    assertThat(recorder.events).containsExactly(
      "enter:computeInvoice:maxBytes=2048:args=[42]",
      "exit:computeInvoice:return=INV-42:thrown=none"
    )
  }

  /**
   * Verifies class-level `@CrashPlay` intercepts both public entry and private `this.` helper calls.
   */
  @Test
  fun `class-level CrashPlay intercepts public and private self-invocations`() {
    val recorder = CapturingHook(active = true)
    RecordingHookRegistry.register(recorder)
    val service = ClassAnnotatedSampleService()

    val total = service.processOrder(baseAmount = 100)

    assertThat(total).isEqualTo(118)
    assertThat(recorder.events).containsExactly(
      "enter:processOrder:maxBytes=1048576:args=[100]",
      "enter:calculateTax:maxBytes=1048576:args=[100]",
      "exit:calculateTax:return=18:thrown=none",
      "exit:processOrder:return=118:thrown=none"
    )
  }

  /**
   * Verifies uncaught exceptions are reported to `onMethodExit` and rethrown untouched.
   */
  @Test
  fun `reports uncaught exception on exit without swallowing it`() {
    val recorder = CapturingHook(active = true)
    RecordingHookRegistry.register(recorder)
    val service = MethodAnnotatedSampleService()

    assertThatThrownBy { service.failingMethod() }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("boom")

    assertThat(recorder.events).containsExactly(
      "enter:failingMethod:maxBytes=1048576:args=[]",
      "exit:failingMethod:return=null:thrown=IllegalStateException:boom"
    )
  }

  /**
   * Verifies repository calls are skipped when inactive and captured when recording is active.
   */
  @Test
  fun `dependency advice captures repository calls only while recording is active`() {
    val repo = SampleDiscountRepository()

    val inactiveHook = CapturingHook(active = false)
    RecordingHookRegistry.register(inactiveHook)
    assertThat(repo.findActiveDiscounts(42)).containsExactly("SAVE10")
    assertThat(inactiveHook.events).isEmpty()

    val activeHook = CapturingHook(active = true)
    RecordingHookRegistry.register(activeHook)
    assertThat(repo.findActiveDiscounts(42)).containsExactly("SAVE10")
    assertThat(activeHook.events).containsExactly(
      "dep:findActiveDiscounts:args=[42]:return=[SAVE10]:thrown=none"
    )
  }

  /**
   * Verifies MyBatis `MapperProxy.invoke` calls are skipped when inactive, ignore `Object` methods,
   * and report the real mapper interface name, method name, args, and return value when active.
   */
  @Test
  fun `mybatis mapper advice captures mapper queries only while recording is active`() {
    val proxy = FakeMyBatisMapperProxy()
    val queryMethod = SampleOrderMapper::class.java.getMethod("findActiveDiscounts", Int::class.java)
    val toStringMethod = Any::class.java.getMethod("toString")

    val inactiveHook = CapturingHook(active = false)
    RecordingHookRegistry.register(inactiveHook)
    assertThat(proxy.invoke(proxy, queryMethod, arrayOf(42))).isEqualTo(listOf("MYBATIS_SAVE10"))
    assertThat(inactiveHook.events).isEmpty()

    val activeHook = CapturingHook(active = true)
    RecordingHookRegistry.register(activeHook)
    assertThat(proxy.invoke(proxy, toStringMethod, null)).isEqualTo("FakeMyBatisMapperProxy")
    assertThat(proxy.invoke(proxy, queryMethod, arrayOf(42))).isEqualTo(listOf("MYBATIS_SAVE10"))
    assertThat(activeHook.events).containsExactly(
      "dep:findActiveDiscounts:args=[42]:return=[MYBATIS_SAVE10]:thrown=none"
    )
    assertThat(activeHook.lastDependencyBeanClass).isEqualTo(SampleOrderMapper::class.java.name)
  }

  /**
   * Verifies advice exceptions are caught fail-open so host application methods never break.
   */
  @Test
  fun `fails open when registered RecordingHook throws`() {
    val calls = AtomicInteger(0)
    RecordingHookRegistry.register(object : RecordingHook {
      override fun isRecordingActive(): Boolean = true
      override fun onMethodEnter(className: String, methodName: String, target: Any?, args: Array<Any?>, maxBufferBytes: Int) {
        calls.incrementAndGet()
        throw RuntimeException("hook enter failure")
      }
      override fun onMethodExit(className: String, methodName: String, target: Any?, returnValue: Any?, thrown: Throwable?, durationMicros: Long) {
        calls.incrementAndGet()
        throw RuntimeException("hook exit failure")
      }
      override fun onDependencyCall(beanClass: String, methodName: String, args: Array<Any?>, returnValue: Any?, thrown: Throwable?, durationMicros: Long) {
        calls.incrementAndGet()
        throw RuntimeException("hook dependency failure")
      }
    })

    val service = MethodAnnotatedSampleService()
    val repo = SampleDiscountRepository()

    assertThat(service.computeInvoice(orderId = 7)).isEqualTo("INV-7")
    assertThat(repo.findActiveDiscounts(7)).containsExactly("SAVE10")
    assertThat(calls.get()).isEqualTo(3)
  }

  /**
   * In-memory [RecordingHook] capturing advice callbacks in exact invocation order.
   *
   * @property active whether [isRecordingActive] returns `true`
   * @author Shashwat Singh
   */
  private class CapturingHook(private val active: Boolean) : RecordingHook {
    val events = mutableListOf<String>()
    var lastDependencyBeanClass: String? = null

    /**
     * Returns whether dependency call capture is enabled for this test hook.
     *
     * @return configured active state
     */
    override fun isRecordingActive(): Boolean = active

    /**
     * Records a formatted enter trace line.
     *
     * @param className declaring class name
     * @param methodName entered method name
     * @param target receiver instance
     * @param args invocation arguments
     * @param maxBufferBytes resolved buffer byte cap
     */
    override fun onMethodEnter(
      className: String,
      methodName: String,
      target: Any?,
      args: Array<Any?>,
      maxBufferBytes: Int
    ) {
      events.add("enter:$methodName:maxBytes=$maxBufferBytes:args=${args.contentToString()}")
    }

    /**
     * Records a formatted exit trace line.
     *
     * @param className declaring class name
     * @param methodName exited method name
     * @param target receiver instance
     * @param returnValue return value on normal exit
     * @param thrown uncaught throwable if any
     * @param durationMicros elapsed duration in microseconds
     */
    override fun onMethodExit(
      className: String,
      methodName: String,
      target: Any?,
      returnValue: Any?,
      thrown: Throwable?,
      durationMicros: Long
    ) {
      val thrownLabel = if (thrown != null) "${thrown::class.java.simpleName}:${thrown.message}" else "none"
      events.add("exit:$methodName:return=$returnValue:thrown=$thrownLabel")
    }

    /**
     * Records a formatted dependency call trace line.
     *
     * @param beanClass declaring repository class name
     * @param methodName invoked method name
     * @param args invocation arguments
     * @param returnValue return value on normal exit
     * @param thrown uncaught throwable if any
     * @param durationMicros elapsed duration in microseconds
     */
    override fun onDependencyCall(
      beanClass: String,
      methodName: String,
      args: Array<Any?>,
      returnValue: Any?,
      thrown: Throwable?,
      durationMicros: Long
    ) {
      val thrownLabel = if (thrown != null) "${thrown::class.java.simpleName}:${thrown.message}" else "none"
      lastDependencyBeanClass = beanClass
      events.add("dep:$methodName:args=${args.contentToString()}:return=$returnValue:thrown=$thrownLabel")
    }
  }
}

/**
 * Marker interface standing in for `org.springframework.data.repository.Repository` in unit tests.
 *
 * @author Shashwat Singh
 */
interface FakeRepositoryMarker

/**
 * Fixture repository subtype intercepted by [io.crashplay.agent.advice.DependencyCallAdvice].
 *
 * @author Shashwat Singh
 */
open class SampleDiscountRepository : FakeRepositoryMarker {
  /**
   * Returns a deterministic list of discount codes for test assertions.
   *
   * @param orderId order identifier
   * @return discount code list
   */
  open fun findActiveDiscounts(orderId: Int): List<String> = listOf("SAVE10")
}

/**
 * Sample MyBatis `@Mapper` interface used to verify [io.crashplay.agent.advice.MyBatisMapperAdvice].
 *
 * @author Shashwat Singh
 */
interface SampleOrderMapper {
  /**
   * Looks up active discounts for an order.
   *
   * @param orderId order identifier
   * @return matching discount codes
   */
  fun findActiveDiscounts(orderId: Int): List<String>
}

/**
 * Stands in for `org.apache.ibatis.binding.MapperProxy` with the exact `invoke` signature.
 *
 * @author Shashwat Singh
 */
open class FakeMyBatisMapperProxy {
  /**
   * Simulates MyBatis's `MapperProxy.invoke(proxy, method, args)` dispatcher.
   *
   * @param proxy dynamic proxy instance
   * @param method target mapper interface method
   * @param args invocation arguments (nullable for 0-arg methods)
   * @return simulated query result
   */
  open fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
    if (method.declaringClass == Any::class.java) {
      return "FakeMyBatisMapperProxy"
    }
    return listOf("MYBATIS_SAVE10")
  }
}

/**
 * Fixture service with method-level `@CrashPlay` annotations.
 *
 * @author Shashwat Singh
 */
open class MethodAnnotatedSampleService {
  /**
   * Annotated sample method with custom `maxBufferBytes`.
   *
   * @param orderId order identifier
   * @return invoice code
   */
  @CrashPlay(maxBufferBytes = 2048)
  open fun computeInvoice(orderId: Int): String = "INV-$orderId"

  /**
   * Unannotated helper method that must not be intercepted.
   *
   * @param value input string
   * @return transformed string
   */
  open fun unannotatedHelper(value: String): String = "$value!"

  /**
   * Annotated method that throws to verify exception pass-through.
   *
   * @return never returns normally
   */
  @CrashPlay
  open fun failingMethod(): String {
    throw IllegalStateException("boom")
  }
}

/**
 * Fixture service with class-level `@CrashPlay` covering private `this.` self-invocations.
 *
 * @author Shashwat Singh
 */
@CrashPlay
open class ClassAnnotatedSampleService {
  /**
   * Entry method delegating to a private helper on `this`.
   *
   * @param baseAmount base order amount
   * @return amount including tax
   */
  open fun processOrder(baseAmount: Int): Int {
    return baseAmount + calculateTax(baseAmount)
  }

  /**
   * Private helper method that must also be intercepted under class-level `@CrashPlay`.
   *
   * @param amount base amount
   * @return computed 18% tax
   */
  private fun calculateTax(amount: Int): Int = (amount * 18) / 100
}
