package io.crashplay.replay.model

import com.fasterxml.jackson.annotation.JsonAlias
import com.fasterxml.jackson.annotation.JsonEnumDefaultValue
import com.fasterxml.jackson.annotation.JsonProperty

/**
 * Root payload model representing the `snapshot-v1.json` contract produced by the CrashPlay agent
 * and consumed by the offline replay engine.
 *
 * @author Shashwat Singh
 */
data class CrashSnapshotPayload(
  val schemaVersion: String,
  val snapshotId: String,
  val environment: String = "unknown",
  val service: String = "unknown",
  val gitCommitSha: String = "",
  val occurredAt: String = "",
  val tags: Map<String, String> = emptyMap(),
  val exception: ExceptionDetails? = null,
  val invocation: TargetFrame,
  val timelineEvents: List<TimelineEvent> = emptyList(),
  val redactionsApplied: List<RedactionRecord> = emptyList()
) {

  /**
   * Returns all recorded dependency calls ordered by their monotonically increasing sequence number.
   *
   * @return ordered list of dependency call timeline events
   */
  fun dependencyCalls(): List<TimelineEvent> =
    timelineEvents
      .filter { it.kind == TimelineEventKind.DEPENDENCY_CALL }
      .sortedBy { it.seq }
}

/**
 * Describes an exception thrown either by the target method or by a recorded dependency call.
 *
 * @author Shashwat Singh
 */
data class ExceptionDetails(
  val type: String,
  val message: String? = null,
  val className: String? = null,
  val methodName: String? = null,
  val fileName: String? = null,
  val lineNumber: Int? = null,
  val stackTrace: List<String> = emptyList()
)

/**
 * Captures the entry and exit state of the target method invocation being replayed.
 *
 * @author Shashwat Singh
 */
data class TargetFrame(
  val className: String,
  val methodName: String,
  val descriptor: String? = null,
  val thisBefore: ObjectSnapshot? = null,
  val args: List<InvocationArgument> = emptyList(),
  val thisAfter: ObjectSnapshot? = null
)

/**
 * Captures the serialized field state of the target object instance (`thisBefore` or `thisAfter`).
 *
 * @author Shashwat Singh
 */
data class ObjectSnapshot(
  @JsonProperty("__type")
  val type: String? = null,
  val fields: Map<String, TypedValue> = emptyMap()
)

/**
 * Wraps a serialized runtime value along with its declared or observed JVM type name.
 * Accepts both `__type` (used in `thisBefore.fields`) and `type` (used in timeline arguments and returns).
 *
 * @author Shashwat Singh
 */
data class TypedValue(
  @JsonProperty("__type")
  @JsonAlias("type")
  val type: String? = null,
  val value: Any? = null
)

/**
 * Captures a single method parameter passed into the target invocation.
 *
 * @author Shashwat Singh
 */
data class InvocationArgument(
  val index: Int,
  val name: String? = null,
  val type: String? = null,
  val value: Any? = null
)

/**
 * Enumerates recognized event kinds inside a snapshot's execution timeline.
 *
 * @author Shashwat Singh
 */
enum class TimelineEventKind {
  METHOD_ENTER,
  DEPENDENCY_CALL,
  EXCEPTION_THROWN,
  METHOD_EXIT,
  @JsonEnumDefaultValue
  UNKNOWN
}

/**
 * Represents a single ordered event recorded during execution of the target method.
 *
 * @author Shashwat Singh
 */
data class TimelineEvent(
  val seq: Int,
  val kind: TimelineEventKind,
  val boundary: String? = null,
  val beanClass: String? = null,
  val className: String? = null,
  val methodName: String? = null,
  val descriptor: String? = null,
  val args: List<TypedValue> = emptyList(),
  val returnValue: TypedValue? = null,
  val threwException: ExceptionDetails? = null,
  val lineNumber: Int? = null,
  val localsAtCrash: Map<String, Any?>? = null,
  val durationMs: Long? = null,
  val timestampOffsetMs: Long = 0
)

/**
 * Records a PII redaction rule applied by the production agent before persisting the snapshot.
 *
 * @author Shashwat Singh
 */
data class RedactionRecord(
  val path: String,
  val strategy: String
)
