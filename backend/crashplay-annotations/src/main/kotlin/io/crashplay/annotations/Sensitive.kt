package io.crashplay.annotations

/**
 * Redaction strategy applied to values marked with [Sensitive].
 *
 * @author Shashwat Singh
 */
enum class MaskMode {
  /** Replaces the sensitive value with a static redaction marker. */
  REDACT,

  /** Replaces the sensitive value with a deterministic hash token to preserve equality checks during replay. */
  HASH_TOKEN,
}

/**
 * Marks a field, property, or value parameter as sensitive so the CrashPlay
 * serializer masks its value before persisting a crash snapshot.
 *
 * @property mode redaction strategy used when masking the annotated value
 * @author Shashwat Singh
 */
@Target(
  AnnotationTarget.FIELD,
  AnnotationTarget.PROPERTY,
  AnnotationTarget.VALUE_PARAMETER,
)
@Retention(AnnotationRetention.RUNTIME)
annotation class Sensitive(
  val mode: MaskMode = MaskMode.REDACT,
)
