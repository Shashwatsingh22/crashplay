package io.crashplay.replay.loader

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule
import com.fasterxml.jackson.module.kotlin.KotlinModule
import io.crashplay.replay.model.CrashSnapshotPayload
import io.crashplay.replay.model.TimelineEventKind
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

/**
 * Exception thrown when a CrashPlay snapshot JSON document cannot be read, parsed, or validated.
 *
 * @author Shashwat Singh
 */
class SnapshotLoadException(
  message: String,
  cause: Throwable? = null
) : RuntimeException(message, cause)

/**
 * Loads and validates `snapshot-v1.json` payloads from strings, streams, files, or paths
 * using Jackson configured with the Kotlin and Java Time modules.
 *
 * @author Shashwat Singh
 */
class SnapshotLoader(
  val objectMapper: ObjectMapper = defaultObjectMapper()
) {
  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * Parses and validates a snapshot payload from a raw JSON string.
   *
   * @param json raw `snapshot-v1.json` content
   * @return validated snapshot payload
   * @throws SnapshotLoadException if the JSON is blank, malformed, or fails validation
   */
  fun load(json: String): CrashSnapshotPayload {
    if (json.isBlank()) {
      log.warn("load - Rejecting blank snapshot JSON input")
      throw SnapshotLoadException("Snapshot JSON must not be blank")
    }
    return try {
      val payload = objectMapper.readValue(json, CrashSnapshotPayload::class.java)
      val validated = validate(payload)
      log.info(
        "load - Loaded snapshotId={} service={} events={}",
        validated.snapshotId,
        validated.service,
        validated.timelineEvents.size
      )
      validated
    } catch (ex: JsonProcessingException) {
      log.error("load - Failed to parse snapshot JSON", ex)
      throw SnapshotLoadException("Invalid snapshot JSON: ${ex.originalMessage}", ex)
    } catch (ex: IOException) {
      log.error("load - IO failure while parsing snapshot JSON", ex)
      throw SnapshotLoadException("Failed to read snapshot JSON", ex)
    }
  }

  /**
   * Parses and validates a snapshot payload from an input stream.
   *
   * @param inputStream stream yielding UTF-8 `snapshot-v1.json` content
   * @return validated snapshot payload
   * @throws SnapshotLoadException if the stream cannot be read, parsed, or validated
   */
  fun load(inputStream: InputStream): CrashSnapshotPayload {
    return try {
      val payload = objectMapper.readValue(inputStream, CrashSnapshotPayload::class.java)
      val validated = validate(payload)
      log.info(
        "load - Loaded snapshotId={} from stream with events={}",
        validated.snapshotId,
        validated.timelineEvents.size
      )
      validated
    } catch (ex: JsonProcessingException) {
      log.error("load - Failed to parse snapshot JSON stream", ex)
      throw SnapshotLoadException("Invalid snapshot JSON stream: ${ex.originalMessage}", ex)
    } catch (ex: IOException) {
      log.error("load - IO failure while reading snapshot stream", ex)
      throw SnapshotLoadException("Failed to read snapshot stream", ex)
    }
  }

  /**
   * Parses and validates a snapshot payload from a filesystem path.
   *
   * @param path path to the `snapshot-v1.json` file
   * @return validated snapshot payload
   * @throws SnapshotLoadException if the file does not exist or cannot be read, parsed, or validated
   */
  fun load(path: Path): CrashSnapshotPayload {
    if (!Files.exists(path)) {
      log.warn("load - Snapshot file not found at path={}", path)
      throw SnapshotLoadException("Snapshot file does not exist: $path")
    }
    return try {
      Files.newInputStream(path).use { stream -> load(stream) }
    } catch (ex: SnapshotLoadException) {
      throw ex
    } catch (ex: IOException) {
      log.error("load - Failed to open snapshot file path={}", path, ex)
      throw SnapshotLoadException("Failed to open snapshot file: $path", ex)
    }
  }

  /**
   * Parses and validates a snapshot payload from a [File] reference.
   *
   * @param file `snapshot-v1.json` file
   * @return validated snapshot payload
   * @throws SnapshotLoadException if the file does not exist or cannot be read, parsed, or validated
   */
  fun load(file: File): CrashSnapshotPayload = load(file.toPath())

  /**
   * Validates required snapshot contract fields before handing the payload to the replay engine.
   *
   * @param payload deserialized snapshot payload
   * @return the same payload when all contract checks pass
   * @throws SnapshotLoadException if any required field is missing or invalid
   */
  private fun validate(payload: CrashSnapshotPayload): CrashSnapshotPayload {
    if (payload.schemaVersion.isBlank()) {
      throw SnapshotLoadException("Snapshot schemaVersion must not be blank")
    }
    if (!payload.schemaVersion.startsWith(SUPPORTED_SCHEMA_PREFIX)) {
      throw SnapshotLoadException(
        "Unsupported snapshot schemaVersion '${payload.schemaVersion}'; expected prefix '$SUPPORTED_SCHEMA_PREFIX'"
      )
    }
    if (payload.snapshotId.isBlank()) {
      throw SnapshotLoadException("Snapshot snapshotId must not be blank")
    }
    if (payload.invocation.className.isBlank()) {
      throw SnapshotLoadException("Snapshot invocation.className must not be blank")
    }
    if (payload.invocation.methodName.isBlank()) {
      throw SnapshotLoadException("Snapshot invocation.methodName must not be blank")
    }
    val seenSequences = mutableSetOf<Int>()
    payload.timelineEvents.forEach { event ->
      if (event.seq < 0) {
        throw SnapshotLoadException("Timeline event seq must be non-negative, found ${event.seq}")
      }
      if (!seenSequences.add(event.seq)) {
        throw SnapshotLoadException("Duplicate timeline event seq detected: ${event.seq}")
      }
      if (event.kind == TimelineEventKind.DEPENDENCY_CALL) {
        if (event.beanClass.isNullOrBlank()) {
          throw SnapshotLoadException("DEPENDENCY_CALL event seq=${event.seq} is missing beanClass")
        }
        if (event.methodName.isNullOrBlank()) {
          throw SnapshotLoadException("DEPENDENCY_CALL event seq=${event.seq} is missing methodName")
        }
      }
    }
    return payload
  }

  companion object {
    private const val SUPPORTED_SCHEMA_PREFIX = "1."

    /**
     * Creates a default [ObjectMapper] configured for CrashPlay snapshot deserialization
     * and runtime value conversion.
     *
     * @return configured Jackson [ObjectMapper]
     */
    fun defaultObjectMapper(): ObjectMapper =
      ObjectMapper()
        .registerModule(KotlinModule.Builder().build())
        .registerModule(JavaTimeModule())
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
        .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE, true)
  }
}
