package io.crashplay.replay.runner

import com.fasterxml.jackson.databind.ObjectMapper
import io.crashplay.replay.hydrate.ServiceHydrator
import io.crashplay.replay.loader.SnapshotLoader
import io.crashplay.replay.model.CrashSnapshotPayload
import io.crashplay.replay.stub.StubCallDispatcher
import io.crashplay.replay.stub.StubMissDiffException
import org.slf4j.LoggerFactory
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.nio.file.Path

/**
 * Classifies the outcome of a deterministic offline replay execution.
 *
 * @author Shashwat Singh
 */
enum class ReplayStatus {
  SUCCEEDED,
  THREW_EXCEPTION,
  STUB_MISS_DIFF
}

/**
 * Structured result returned by [CrashPlayJUnitRunner.replay] summarizing execution outcome,
 * return value or thrown exception, stub mismatch details, and invoked stub count.
 *
 * @author Shashwat Singh
 */
data class ReplayResult(
  val status: ReplayStatus,
  val returnValue: Any? = null,
  val exception: Throwable? = null,
  val stubMissDiff: StubMissDiffException? = null,
  val invokedStubCount: Int = 0,
  val durationMs: Long = 0
) {
  /**
   * Returns `true` when the target method completed without throwing an exception or stub miss.
   */
  val isSuccess: Boolean
    get() = status == ReplayStatus.SUCCEEDED

  /**
   * Returns `true` when the target method threw a non-stub-miss runtime exception.
   */
  val isException: Boolean
    get() = status == ReplayStatus.THREW_EXCEPTION

  /**
   * Returns `true` when execution diverged from a recorded dependency call.
   */
  val isStubMiss: Boolean
    get() = status == ReplayStatus.STUB_MISS_DIFF
}

/**
 * Programmatic entry point for replaying captured CrashPlay snapshots inside JUnit tests
 * without booting Spring or connecting to external databases/APIs.
 *
 * @author Shashwat Singh
 */
class CrashPlayJUnitRunner(
  private val snapshotLoader: SnapshotLoader = SnapshotLoader(),
  private val objectMapper: ObjectMapper = snapshotLoader.objectMapper,
  private val serviceHydrator: ServiceHydrator = ServiceHydrator(objectMapper)
) {
  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * Loads a snapshot from raw JSON and replays its target method on `targetClass`.
   *
   * @param snapshotJson raw `snapshot-v1.json` content
   * @param targetClass compiled service class matching the snapshot target
   * @return structured [ReplayResult]
   */
  fun <T : Any> replay(snapshotJson: String, targetClass: Class<T>): ReplayResult {
    val snapshot = snapshotLoader.load(snapshotJson)
    return replay(snapshot, targetClass)
  }

  /**
   * Loads a snapshot from a filesystem [Path] and replays its target method on `targetClass`.
   *
   * @param snapshotPath path to the `snapshot-v1.json` file
   * @param targetClass compiled service class matching the snapshot target
   * @return structured [ReplayResult]
   */
  fun <T : Any> replay(snapshotPath: Path, targetClass: Class<T>): ReplayResult {
    val snapshot = snapshotLoader.load(snapshotPath)
    return replay(snapshot, targetClass)
  }

  /**
   * Loads a snapshot from a [File] and replays its target method on `targetClass`.
   *
   * @param snapshotFile `snapshot-v1.json` file
   * @param targetClass compiled service class matching the snapshot target
   * @return structured [ReplayResult]
   */
  fun <T : Any> replay(snapshotFile: File, targetClass: Class<T>): ReplayResult {
    val snapshot = snapshotLoader.load(snapshotFile)
    return replay(snapshot, targetClass)
  }

  /**
   * Hydrates `targetClass` with `snapshot.invocation.thisBefore` and ByteBuddy dependency stubs,
   * invokes the recorded target method with deserialized arguments, and captures the outcome.
   *
   * @param snapshot parsed and validated snapshot payload
   * @param targetClass compiled service class to instantiate and execute
   * @param explicitStubs optional caller-supplied stub instances keyed by field name or FQCN
   * @return structured [ReplayResult] describing return value, exception, or stub mismatch
   */
  fun <T : Any> replay(
    snapshot: CrashSnapshotPayload,
    targetClass: Class<T>,
    explicitStubs: Map<String, Any> = emptyMap()
  ): ReplayResult {
    val frame = snapshot.invocation
    log.info(
      "replay - Starting replay snapshotId={} target={}.{}",
      snapshot.snapshotId,
      targetClass.name,
      frame.methodName
    )

    val dispatcher = StubCallDispatcher(snapshot.dependencyCalls(), objectMapper)
    val instance = serviceHydrator.hydrate(
      targetClass = targetClass,
      thisBefore = frame.thisBefore,
      dispatcher = dispatcher,
      explicitStubs = explicitStubs
    )
    val method = resolveTargetMethod(targetClass, frame.methodName, frame.descriptor, frame.args.size)
    method.isAccessible = true
    val args = deserializeInvocationArgs(snapshot, method)

    val startNanos = System.nanoTime()
    return try {
      val returnValue = method.invoke(instance, *args)
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      log.info(
        "replay - Replay succeeded snapshotId={} stubsInvoked={} durationMs={}",
        snapshot.snapshotId,
        dispatcher.invokedCallCount,
        elapsedMs
      )
      ReplayResult(
        status = ReplayStatus.SUCCEEDED,
        returnValue = returnValue,
        invokedStubCount = dispatcher.invokedCallCount,
        durationMs = elapsedMs
      )
    } catch (ex: InvocationTargetException) {
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      val cause = ex.targetException ?: ex
      handleReplayThrowable(snapshot.snapshotId, cause, dispatcher.invokedCallCount, elapsedMs)
    } catch (ex: StubMissDiffException) {
      val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
      handleReplayThrowable(snapshot.snapshotId, ex, dispatcher.invokedCallCount, elapsedMs)
    }
  }

  /**
   * Translates a thrown exception into either `STUB_MISS_DIFF` or `THREW_EXCEPTION` [ReplayResult].
   *
   * @param snapshotId identifier of the replayed snapshot
   * @param throwable unwrapped throwable raised during method invocation
   * @param invokedStubCount number of stub calls matched before the throwable occurred
   * @param elapsedMs elapsed replay duration in milliseconds
   * @return structured [ReplayResult]
   */
  private fun handleReplayThrowable(
    snapshotId: String,
    throwable: Throwable,
    invokedStubCount: Int,
    elapsedMs: Long
  ): ReplayResult {
    return if (throwable is StubMissDiffException) {
      log.warn(
        "handleReplayThrowable - Stub miss during replay snapshotId={} seq={} reason={}",
        snapshotId,
        throwable.sequence,
        throwable.reason
      )
      ReplayResult(
        status = ReplayStatus.STUB_MISS_DIFF,
        exception = throwable,
        stubMissDiff = throwable,
        invokedStubCount = invokedStubCount,
        durationMs = elapsedMs
      )
    } else {
      log.info(
        "handleReplayThrowable - Replay threw {} during snapshotId={} stubsInvoked={} durationMs={}",
        throwable.javaClass.name,
        snapshotId,
        invokedStubCount,
        elapsedMs
      )
      ReplayResult(
        status = ReplayStatus.THREW_EXCEPTION,
        exception = throwable,
        invokedStubCount = invokedStubCount,
        durationMs = elapsedMs
      )
    }
  }

  /**
   * Resolves the target method on `targetClass` (walking superclasses) by name, arity,
   * and optional JVM method descriptor.
   *
   * @param targetClass class declaring or inheriting the target method
   * @param methodName recorded method name
   * @param descriptor optional JVM method descriptor (e.g. `(Lcom/acme/Order;)V`)
   * @param arity number of recorded invocation arguments
   * @return resolved reflected [Method]
   * @throws NoSuchMethodException if no matching method exists on `targetClass`
   */
  private fun resolveTargetMethod(
    targetClass: Class<*>,
    methodName: String,
    descriptor: String?,
    arity: Int
  ): Method {
    val candidates = mutableListOf<Method>()
    var current: Class<*>? = targetClass
    while (current != null && current != Any::class.java) {
      current.declaredMethods
        .filter { it.name == methodName && it.parameterCount == arity }
        .forEach { candidates.add(it) }
      current = current.superclass
    }

    if (candidates.isEmpty()) {
      throw NoSuchMethodException("No method '$methodName' with $arity parameters found on ${targetClass.name}")
    }
    if (!descriptor.isNullOrBlank()) {
      val exactMatch = candidates.firstOrNull { buildMethodDescriptor(it) == descriptor }
      if (exactMatch != null) {
        return exactMatch
      }
    }
    return candidates.first()
  }

  /**
   * Builds a standard JVM method descriptor string for overload disambiguation.
   *
   * @param method reflected method
   * @return JVM descriptor string such as `(Ljava/util/List;J)V`
   */
  private fun buildMethodDescriptor(method: Method): String {
    val params = method.parameterTypes.joinToString(separator = "") { classToDescriptor(it) }
    val ret = classToDescriptor(method.returnType)
    return "($params)$ret"
  }

  /**
   * Converts a Java [Class] into its JVM bytecode type descriptor token.
   *
   * @param type class to encode
   * @return JVM descriptor token
   */
  private fun classToDescriptor(type: Class<*>): String =
    when {
      type == Void.TYPE -> "V"
      type == Boolean::class.javaPrimitiveType -> "Z"
      type == Byte::class.javaPrimitiveType -> "B"
      type == Short::class.javaPrimitiveType -> "S"
      type == Char::class.javaPrimitiveType -> "C"
      type == Int::class.javaPrimitiveType -> "I"
      type == Long::class.javaPrimitiveType -> "J"
      type == Float::class.javaPrimitiveType -> "F"
      type == Double::class.javaPrimitiveType -> "D"
      type.isArray -> type.name.replace('.', '/')
      else -> "L${type.name.replace('.', '/')};"
    }

  /**
   * Deserializes invocation arguments sorted by recorded index to match the target method's
   * generic parameter types.
   *
   * @param snapshot snapshot payload containing recorded arguments
   * @param method resolved target method
   * @return argument array aligned with `method.parameterTypes`
   */
  private fun deserializeInvocationArgs(snapshot: CrashSnapshotPayload, method: Method): Array<Any?> {
    val orderedArgs = snapshot.invocation.args.sortedBy { it.index }
    val paramTypes = method.genericParameterTypes
    return Array(paramTypes.size) { idx ->
      val rawValue = orderedArgs.getOrNull(idx)?.value
      if (rawValue == null) {
        null
      } else {
        val javaType = objectMapper.typeFactory.constructType(paramTypes[idx])
        objectMapper.convertValue(rawValue, javaType)
      }
    }
  }
}
