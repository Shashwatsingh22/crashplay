package io.crashplay.agent.advice

import io.crashplay.agent.hook.RecordingHookRegistry
import net.bytebuddy.asm.Advice
import net.bytebuddy.implementation.bytecode.assign.Assigner
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.lang.reflect.Method

/**
 * The code we add to the MyBatis method that runs every mapper query: `MapperProxy.invoke(proxy, method, args)`.
 *
 * It reports each query's inputs and result, but only while a `@CrashPlay` method is being recorded.
 * Because the code is copied into the MyBatis class, everything it uses here must be public.
 *
 * @author Shashwat Singh
 */
object MyBatisMapperAdvice {
  /** Returned by [onEnter] when this query should not be recorded. */
  const val NOT_RECORDING: Long = -1L

  @JvmField
  val log: Logger = LoggerFactory.getLogger(MyBatisMapperAdvice::class.java)

  /**
   * Runs just before the query and notes the start time.
   *
   * @return start time in nanoseconds, or [NOT_RECORDING] if the query should not be recorded
   */
  @JvmStatic
  @Advice.OnMethodEnter
  fun onEnter(): Long {
    try {
      if (!RecordingHookRegistry.active.isRecordingActive()) {
        return NOT_RECORDING
      }
      return System.nanoTime()
    } catch (error: Throwable) {
      // A CrashPlay problem must never break the app's query.
      log.warn("onEnter - Could not record the query start; the app continues normally", error)
      return NOT_RECORDING
    }
  }

  /**
   * Runs just after the query and reports its inputs and its result or error.
   *
   * @param mapperMethod mapper method the app called, such as `findActiveDiscounts`
   * @param mapperArgs values passed to the mapper method, or `null` if it takes none
   * @param returnValue rows MyBatis returned, or `null` if the query failed or returns nothing
   * @param thrown error the query threw, or `null` if it succeeded
   * @param startNanos start time returned by [onEnter]
   */
  @JvmStatic
  @Advice.OnMethodExit(onThrowable = Throwable::class)
  fun onExit(
    @Advice.Argument(1) mapperMethod: Method?,
    @Advice.Argument(2) mapperArgs: Array<Any?>?,
    @Advice.Return(readOnly = true, typing = Assigner.Typing.DYNAMIC) returnValue: Any?,
    @Advice.Thrown thrown: Throwable?,
    @Advice.Enter startNanos: Long
  ) {
    if (startNanos < 0L || mapperMethod == null) {
      return
    }
    // toString(), hashCode() and equals() also pass through here, but they are not queries.
    if (mapperMethod.declaringClass == Any::class.java) {
      return
    }

    try {
      val durationNanos = System.nanoTime() - startNanos
      RecordingHookRegistry.active.onDependencyCall(
        beanClass = mapperMethod.declaringClass.name,
        methodName = mapperMethod.name,
        args = mapperArgs ?: emptyArray(),
        returnValue = returnValue,
        thrown = thrown,
        durationMicros = durationNanos / 1_000L
      )
    } catch (error: Throwable) {
      // A CrashPlay problem must never break the app's query.
      log.warn("onExit - Could not record the query result; the app continues normally", error)
    }
  }
}
