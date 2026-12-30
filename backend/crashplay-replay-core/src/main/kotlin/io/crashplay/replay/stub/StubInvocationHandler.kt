package io.crashplay.replay.stub

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import io.crashplay.replay.loader.SnapshotLoader
import io.crashplay.replay.model.ExceptionDetails
import io.crashplay.replay.model.TimelineEvent
import io.crashplay.replay.model.TimelineEventKind
import net.bytebuddy.ByteBuddy
import net.bytebuddy.description.method.MethodDescription
import net.bytebuddy.dynamic.loading.ClassLoadingStrategy
import net.bytebuddy.implementation.InvocationHandlerAdapter
import net.bytebuddy.matcher.ElementMatchers
import org.objenesis.Objenesis
import org.objenesis.ObjenesisStd
import org.slf4j.LoggerFactory
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.math.BigDecimal
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared sequential dispatcher that matches live collaborator method calls during replay
 * against recorded `DEPENDENCY_CALL` events in strict chronological order.
 *
 * @author Shashwat Singh
 */
class StubCallDispatcher(
  dependencyCalls: List<TimelineEvent>,
  val objectMapper: ObjectMapper = SnapshotLoader.defaultObjectMapper()
) {
  private val log = LoggerFactory.getLogger(this::class.java)
  private val orderedCalls: List<TimelineEvent> = dependencyCalls
    .filter { it.kind == TimelineEventKind.DEPENDENCY_CALL }
    .sortedBy { it.seq }
  private val cursor = AtomicInteger(0)
  private val hitCounter = AtomicInteger(0)

  /**
   * Total number of recorded dependency calls successfully dispatched so far.
   */
  val invokedCallCount: Int
    get() = hitCounter.get()

  /**
   * Ordered list of recorded dependency call events managed by this dispatcher.
   */
  val recordedCalls: List<TimelineEvent>
    get() = orderedCalls

  /**
   * Resets the dispatcher cursor and hit counter back to the beginning of the recorded timeline.
   */
  fun reset() {
    cursor.set(0)
    hitCounter.set(0)
    log.debug("reset - Reset dispatcher cursor for {} recorded calls", orderedCalls.size)
  }

  /**
   * Matches an actual collaborator invocation against the next recorded dependency call event.
   * Replays the recorded return value (converted to the method's declared generic return type)
   * or throws the recorded exception. Throws [StubMissDiffException] if the call sequence,
   * target bean/method, or arguments diverge from the snapshot.
   *
   * @param actualBeanClass fully qualified class name of the stubbed collaborator type
   * @param method reflected method invoked on the stub proxy
   * @param actualArgs runtime argument array passed to the method
   * @return deserialized return value matching `method.genericReturnType`
   * @throws StubMissDiffException when the call does not match the next recorded event
   */
  fun dispatch(actualBeanClass: String, method: Method, actualArgs: Array<Any?>): Any? {
    val index = cursor.get()
    val actualArgList = actualArgs.toList()

    if (index >= orderedCalls.size) {
      log.warn(
        "dispatch - Unexpected call {}.{} with args={} beyond {} recorded calls",
        actualBeanClass,
        method.name,
        actualArgList,
        orderedCalls.size
      )
      throw StubMissDiffException(
        expectedBean = "<none>",
        expectedMethod = "<none>",
        expectedArgs = emptyList(),
        actualArgs = actualArgList,
        sequence = index + 1,
        actualBean = actualBeanClass,
        actualMethod = method.name,
        reason = "UNEXPECTED_CALL"
      )
    }

    val expected = orderedCalls[index]
    val expectedBean = expected.beanClass.orEmpty()
    val expectedMethod = expected.methodName.orEmpty()

    if (expectedBean != actualBeanClass || expectedMethod != method.name) {
      val expectedRawArgs = expected.args.map { it.value }
      log.warn(
        "dispatch - Method mismatch at seq={}: expected {}.{} but got {}.{}",
        expected.seq,
        expectedBean,
        expectedMethod,
        actualBeanClass,
        method.name
      )
      throw StubMissDiffException(
        expectedBean = expectedBean,
        expectedMethod = expectedMethod,
        expectedArgs = expectedRawArgs,
        actualArgs = actualArgList,
        sequence = expected.seq,
        actualBean = actualBeanClass,
        actualMethod = method.name,
        reason = "METHOD_MISMATCH"
      )
    }

    val normalizedExpectedArgs = normalizeExpectedArgs(expected, method)
    if (!argumentsMatch(normalizedExpectedArgs, actualArgList)) {
      log.warn(
        "dispatch - Argument mismatch at seq={} for {}.{}: expected={} actual={}",
        expected.seq,
        expectedBean,
        expectedMethod,
        normalizedExpectedArgs,
        actualArgList
      )
      throw StubMissDiffException(
        expectedBean = expectedBean,
        expectedMethod = expectedMethod,
        expectedArgs = normalizedExpectedArgs,
        actualArgs = actualArgList,
        sequence = expected.seq,
        actualBean = actualBeanClass,
        actualMethod = method.name,
        reason = "ARGUMENT_MISMATCH"
      )
    }

    cursor.incrementAndGet()
    hitCounter.incrementAndGet()
    log.debug(
      "dispatch - Matched seq={} {}.{} args={}",
      expected.seq,
      expectedBean,
      expectedMethod,
      actualArgList
    )

    expected.threwException?.let { exDetails ->
      throw instantiateException(exDetails)
    }

    return convertReturnValue(expected, method)
  }

  /**
   * Converts recorded argument values to the method's declared generic parameter types
   * when possible so JSON number/map representations align with runtime JVM types.
   *
   * @param expected recorded dependency call event
   * @param method reflected collaborator method
   * @return normalized expected argument list
   */
  private fun normalizeExpectedArgs(expected: TimelineEvent, method: Method): List<Any?> {
    val paramTypes = method.genericParameterTypes
    return expected.args.mapIndexed { idx, typedArg ->
      val raw = typedArg.value
      if (raw == null || idx >= paramTypes.size) {
        raw
      } else {
        try {
          val javaType = objectMapper.typeFactory.constructType(paramTypes[idx])
          objectMapper.convertValue<Any?>(raw, javaType)
        } catch (ex: IllegalArgumentException) {
          log.debug(
            "normalizeExpectedArgs - Keeping raw value for seq={} arg[{}]: {}",
            expected.seq,
            idx,
            ex.message
          )
          raw
        }
      }
    }
  }

  /**
   * Converts a recorded return value to the invoked method's declared generic return type.
   *
   * @param expected matched dependency call event
   * @param method reflected collaborator method
   * @return converted return value, or `null` for void/null responses
   */
  private fun convertReturnValue(expected: TimelineEvent, method: Method): Any? {
    val returnType = method.returnType
    if (returnType == Void.TYPE || returnType == Void::class.java) {
      return null
    }
    val rawReturn = expected.returnValue?.value ?: return defaultValueFor(returnType)
    val javaType = objectMapper.typeFactory.constructType(method.genericReturnType)
    return objectMapper.convertValue(rawReturn, javaType)
  }

  /**
   * Returns a safe default value for primitive return types when a recorded return value is null.
   *
   * @param returnType declared Java return class
   * @return primitive zero/false default, or `null` for reference types
   */
  private fun defaultValueFor(returnType: Class<*>): Any? =
    when (returnType) {
      Boolean::class.javaPrimitiveType -> false
      Byte::class.javaPrimitiveType -> 0.toByte()
      Short::class.javaPrimitiveType -> 0.toShort()
      Int::class.javaPrimitiveType -> 0
      Long::class.javaPrimitiveType -> 0L
      Float::class.javaPrimitiveType -> 0.0f
      Double::class.javaPrimitiveType -> 0.0
      Char::class.javaPrimitiveType -> '\u0000'
      else -> null
    }

  /**
   * Instantiates the recorded exception class if present on the classpath, falling back to
   * a generic [RuntimeException] when the exact type cannot be constructed.
   *
   * @param details recorded exception metadata
   * @return throwable instance to raise during replay
   */
  private fun instantiateException(details: ExceptionDetails): Throwable {
    return try {
      val exceptionClass = Class.forName(details.type)
      if (!Throwable::class.java.isAssignableFrom(exceptionClass)) {
        return RuntimeException("${details.type}: ${details.message.orEmpty()}")
      }
      val messageCtor = runCatching { exceptionClass.getConstructor(String::class.java) }.getOrNull()
      if (messageCtor != null) {
        messageCtor.newInstance(details.message) as Throwable
      } else {
        val noArgCtor = runCatching { exceptionClass.getConstructor() }.getOrNull()
        if (noArgCtor != null) {
          noArgCtor.newInstance() as Throwable
        } else {
          RuntimeException("${details.type}: ${details.message.orEmpty()}")
        }
      }
    } catch (ex: ReflectiveOperationException) {
      log.warn("instantiateException - Unable to instantiate {}, wrapping in RuntimeException", details.type, ex)
      RuntimeException("${details.type}: ${details.message.orEmpty()}", ex)
    }
  }

  /**
   * Checks whether two argument lists match element-by-element using structural comparison.
   *
   * @param expected normalized expected arguments
   * @param actual runtime arguments passed during replay
   * @return `true` if sizes match and every corresponding element matches
   */
  private fun argumentsMatch(expected: List<Any?>, actual: List<Any?>): Boolean {
    if (expected.size != actual.size) {
      return false
    }
    return expected.indices.all { idx -> valuesMatch(expected[idx], actual[idx]) }
  }

  /**
   * Compares an expected value against an actual runtime value, handling numeric widening,
   * collections, arrays, maps, and POJO-to-map structural equivalence.
   *
   * @param expected expected value from snapshot
   * @param actual runtime argument value
   * @return `true` when both values are structurally equivalent
   */
  private fun valuesMatch(expected: Any?, actual: Any?): Boolean {
    if (expected === actual) {
      return true
    }
    if (expected == null || actual == null) {
      return false
    }
    if (expected is Number && actual is Number) {
      return numbersEqual(expected, actual)
    }
    if (expected is Collection<*> && actual is Collection<*>) {
      if (expected.size != actual.size) {
        return false
      }
      return expected.zip(actual).all { (expItem, actItem) -> valuesMatch(expItem, actItem) }
    }
    if (expected is Map<*, *> && actual is Map<*, *>) {
      if (expected.keys != actual.keys) {
        return false
      }
      return expected.keys.all { key -> valuesMatch(expected[key], actual[key]) }
    }
    if (expected.javaClass.isArray && actual.javaClass.isArray) {
      val expList = arrayToList(expected)
      val actList = arrayToList(actual)
      return argumentsMatch(expList, actList)
    }
    if (expected == actual) {
      return true
    }
    return jsonTreesEqual(expected, actual)
  }

  /**
   * Compares two [Number] instances numerically without failing on Integer-vs-Long boxing differences.
   *
   * @param left first numeric value
   * @param right second numeric value
   * @return `true` if numerically equal
   */
  private fun numbersEqual(left: Number, right: Number): Boolean {
    val leftDecimal = toBigDecimalOrNull(left)
    val rightDecimal = toBigDecimalOrNull(right)
    if (leftDecimal != null && rightDecimal != null) {
      return leftDecimal.compareTo(rightDecimal) == 0
    }
    return left.toDouble() == right.toDouble()
  }

  /**
   * Converts finite numeric values to [BigDecimal] for exact cross-type comparison.
   *
   * @param value numeric value to convert
   * @return [BigDecimal] representation, or `null` for NaN/Infinite floats
   */
  private fun toBigDecimalOrNull(value: Number): BigDecimal? =
    when (value) {
      is BigDecimal -> value
      is Byte, is Short, is Int, is Long -> BigDecimal.valueOf(value.toLong())
      is Float -> if (value.isFinite()) BigDecimal.valueOf(value.toDouble()) else null
      is Double -> if (value.isFinite()) BigDecimal.valueOf(value) else null
      else -> runCatching { BigDecimal(value.toString()) }.getOrNull()
    }

  /**
   * Converts any primitive or object array into a boxed list for element-wise comparison.
   *
   * @param array array instance
   * @return list containing array elements in order
   */
  private fun arrayToList(array: Any): List<Any?> {
    val length = java.lang.reflect.Array.getLength(array)
    return (0 until length).map { idx -> java.lang.reflect.Array.get(array, idx) }
  }

  /**
   * Falls back to Jackson [JsonNode] tree equality to compare POJOs against deserialized maps.
   *
   * @param expected expected value
   * @param actual actual value
   * @return `true` if both serialize to equal JSON trees
   */
  private fun jsonTreesEqual(expected: Any, actual: Any): Boolean =
    try {
      val expectedTree: JsonNode = objectMapper.valueToTree(expected)
      val actualTree: JsonNode = objectMapper.valueToTree(actual)
      expectedTree == actualTree
    } catch (ex: IllegalArgumentException) {
      log.debug("jsonTreesEqual - Unable to compare values via JSON tree: {}", ex.message)
      false
    }
}

/**
 * ByteBuddy-backed [InvocationHandler] that delegates collaborator method invocations to a
 * sequential [StubCallDispatcher] while handling `Object` identity methods safely.
 *
 * @author Shashwat Singh
 */
class StubInvocationHandler(
  private val targetBeanClass: String,
  private val dispatcher: StubCallDispatcher
) : InvocationHandler {
  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * Intercepts a method call on a ByteBuddy stub proxy and delegates non-`Object` calls
   * to the sequential [StubCallDispatcher].
   *
   * @param proxy stub proxy instance
   * @param method invoked method descriptor
   * @param args invocation arguments (or `null` for zero-arg methods)
   * @return replayed return value from the snapshot
   */
  override fun invoke(proxy: Any?, method: Method, args: Array<Any?>?): Any? {
    if (isObjectUtilityMethod(method)) {
      return handleObjectMethod(proxy, method, args)
    }
    log.debug("invoke - Intercepting {}.{}", targetBeanClass, method.name)
    return dispatcher.dispatch(targetBeanClass, method, args ?: emptyArray())
  }

  /**
   * Returns `true` for standard `java.lang.Object` utility methods that must not consume
   * recorded stub calls.
   *
   * @param method invoked method
   * @return `true` if the method is `toString`, `hashCode`, `equals`, or declared on [Any]
   */
  private fun isObjectUtilityMethod(method: Method): Boolean =
    method.declaringClass == Any::class.java ||
      (method.name == "toString" && method.parameterCount == 0) ||
      (method.name == "hashCode" && method.parameterCount == 0) ||
      (method.name == "equals" && method.parameterCount == 1)

  /**
   * Provides safe default behavior for `toString`, `hashCode`, and `equals` on stub proxies.
   *
   * @param proxy stub proxy instance
   * @param method utility method invoked
   * @param args method arguments
   * @return default utility return value
   */
  private fun handleObjectMethod(proxy: Any?, method: Method, args: Array<Any?>?): Any? =
    when (method.name) {
      "toString" -> "CrashPlayStub($targetBeanClass)"
      "hashCode" -> System.identityHashCode(proxy)
      "equals" -> proxy === args?.firstOrNull()
      else -> null
    }

  companion object {
    private val log = LoggerFactory.getLogger(StubInvocationHandler::class.java)

    /**
     * Generates a ByteBuddy stub proxy for the given interface or non-final class backed by
     * a shared sequential [StubCallDispatcher].
     *
     * @param beanType collaborator interface or non-final class to stub
     * @param dispatcher shared sequential call dispatcher
     * @param objenesis Objenesis allocator used to bypass constructors
     * @return stubbed collaborator instance
     * @throws IllegalArgumentException if `beanType` is a final class or primitive
     */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> createStub(
      beanType: Class<T>,
      dispatcher: StubCallDispatcher,
      objenesis: Objenesis = ObjenesisStd()
    ): T {
      if (beanType.isPrimitive || beanType.isEnum || (!beanType.isInterface && Modifier.isFinal(beanType.modifiers))) {
        throw IllegalArgumentException("Cannot create ByteBuddy stub for non-subclassable type: ${beanType.name}")
      }

      val handler = StubInvocationHandler(beanType.name, dispatcher)
      val matcher = ElementMatchers.any<MethodDescription>()
        .and(
          ElementMatchers.not(ElementMatchers.isDeclaredBy(Any::class.java))
            .or(ElementMatchers.isToString())
            .or(ElementMatchers.isHashCode())
            .or(ElementMatchers.isEquals())
        )

      val builder = if (beanType.isInterface) {
        ByteBuddy()
          .subclass(Any::class.java)
          .implement(beanType)
      } else {
        ByteBuddy()
          .subclass(beanType)
      }

      val classLoader = beanType.classLoader
        ?: Thread.currentThread().contextClassLoader
        ?: StubInvocationHandler::class.java.classLoader

      val proxyClass = builder
        .method(matcher)
        .intercept(InvocationHandlerAdapter.of(handler))
        .make()
        .load(classLoader, ClassLoadingStrategy.Default.WRAPPER)
        .loaded

      val instance = objenesis.newInstance(proxyClass) as T
      log.debug("createStub - Created ByteBuddy stub for {}", beanType.name)
      return instance
    }

    /**
     * Convenience overload that builds a dedicated [StubCallDispatcher] for the given recorded
     * dependency calls and returns a stubbed collaborator proxy.
     *
     * @param beanType collaborator interface or non-final class to stub
     * @param dependencyCalls recorded dependency call events
     * @param objectMapper Jackson mapper used for argument/return conversions
     * @return stubbed collaborator instance
     */
    fun <T : Any> createStub(
      beanType: Class<T>,
      dependencyCalls: List<TimelineEvent>,
      objectMapper: ObjectMapper = SnapshotLoader.defaultObjectMapper()
    ): T {
      val dispatcher = StubCallDispatcher(dependencyCalls, objectMapper)
      return createStub(beanType, dispatcher)
    }
  }
}
