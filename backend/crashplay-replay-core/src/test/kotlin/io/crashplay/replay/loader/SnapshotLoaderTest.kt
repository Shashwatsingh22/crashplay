package io.crashplay.replay.loader

import io.crashplay.replay.model.TimelineEventKind
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Unit tests verifying [SnapshotLoader] parsing, multi-source loading, and contract validation.
 *
 * @author Shashwat Singh
 */
class SnapshotLoaderTest {
  private val loader = SnapshotLoader()

  /**
   * Builds a valid `snapshot-v1.json` sample payload aligned with `docs/09` Section 2.
   *
   * @return valid snapshot JSON string
   */
  private fun validSnapshotJson(): String = """
    {
      "schemaVersion": "1.0",
      "snapshotId": "01JXYZ0001",
      "environment": "production",
      "service": "checkout-api",
      "gitCommitSha": "a1b2c3d4e5f6",
      "occurredAt": "2026-12-28T11:30:00.123Z",
      "tags": {
        "customerId": "CUST_9981",
        "thread": "http-nio-8080-exec-14"
      },
      "extraUnknownField": "ignored-safely",
      "exception": {
        "type": "java.lang.NullPointerException",
        "message": "Cannot invoke Discount.applyTo because primaryDiscount is null",
        "className": "io.crashplay.replay.fixture.OrderBillingService",
        "methodName": "generateOrderInvoice",
        "fileName": "OrderBillingService.kt",
        "lineNumber": 175,
        "stackTrace": [
          "io.crashplay.replay.fixture.OrderBillingService.generateOrderInvoice(OrderBillingService.kt:175)"
        ]
      },
      "invocation": {
        "className": "io.crashplay.replay.fixture.OrderBillingService",
        "methodName": "generateOrderInvoice",
        "descriptor": "(Lio/crashplay/replay/fixture/Order;)Lio/crashplay/replay/fixture/Invoice;",
        "thisBefore": {
          "__type": "io.crashplay.replay.fixture.OrderBillingService",
          "fields": {
            "lookupIds": { "__type": "java.util.List", "value": [] },
            "billingProfileIds": { "__type": "java.util.List", "value": [901, 902] }
          }
        },
        "args": [
          {
            "index": 0,
            "name": "order",
            "type": "io.crashplay.replay.fixture.Order",
            "value": {
              "id": 42,
              "tierId": 5,
              "shippingAddress": {
                "id": 101
              }
            }
          }
        ]
      },
      "timelineEvents": [
        {
          "seq": 1,
          "kind": "METHOD_ENTER",
          "className": "OrderBillingService",
          "methodName": "generateOrderInvoice",
          "timestampOffsetMs": 0
        },
        {
          "seq": 2,
          "kind": "DEPENDENCY_CALL",
          "boundary": "JPA_REPOSITORY",
          "beanClass": "io.crashplay.replay.fixture.DiscountRepository",
          "methodName": "findActiveDiscounts",
          "args": [
            { "type": "java.util.List", "value": [101] },
            { "type": "java.lang.Long", "value": 5 }
          ],
          "returnValue": { "type": "java.util.ArrayList", "value": [] },
          "threwException": null,
          "durationMs": 12,
          "timestampOffsetMs": 4
        },
        {
          "seq": 3,
          "kind": "FUTURE_CUSTOM_EVENT",
          "timestampOffsetMs": 9
        }
      ],
      "redactionsApplied": [
        { "path": "args[0].value.customerSsn", "strategy": "HASH_TOKEN" }
      ]
    }
  """.trimIndent()

  /**
   * Verifies valid JSON loads cleanly from string, stream, path, and file sources.
   *
   * @param tempDir JUnit-managed temporary directory
   */
  @Test
  fun `loads valid snapshot from string stream path and file`(@TempDir tempDir: Path) {
    val json = validSnapshotJson()
    val path = tempDir.resolve("snapshot-v1.json")
    Files.writeString(path, json, StandardCharsets.UTF_8)

    val fromString = loader.load(json)
    val fromStream = loader.load(ByteArrayInputStream(json.toByteArray(StandardCharsets.UTF_8)))
    val fromPath = loader.load(path)
    val fromFile = loader.load(path.toFile())

    assertThat(fromString.snapshotId).isEqualTo("01JXYZ0001")
    assertThat(fromString.service).isEqualTo("checkout-api")
    assertThat(fromString.invocation.thisBefore?.fields).containsKeys("lookupIds", "billingProfileIds")
    assertThat(fromString.dependencyCalls()).hasSize(1)
    assertThat(fromString.dependencyCalls().first().seq).isEqualTo(2)
    assertThat(fromString.timelineEvents.last().kind).isEqualTo(TimelineEventKind.UNKNOWN)
    assertThat(fromStream).isEqualTo(fromString)
    assertThat(fromPath).isEqualTo(fromString)
    assertThat(fromFile).isEqualTo(fromString)
  }

  /**
   * Verifies blank JSON input is rejected with [SnapshotLoadException].
   */
  @Test
  fun `rejects blank json`() {
    assertThatThrownBy { loader.load("   ") }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("blank")
  }

  /**
   * Verifies corrupt/malformed JSON input is rejected with [SnapshotLoadException].
   */
  @Test
  fun `rejects corrupt json`() {
    assertThatThrownBy { loader.load("{not-valid-json") }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("Invalid snapshot JSON")
  }

  /**
   * Verifies missing snapshot files produce a clear [SnapshotLoadException].
   *
   * @param tempDir JUnit-managed temporary directory
   */
  @Test
  fun `rejects missing file`(@TempDir tempDir: Path) {
    val missing = tempDir.resolve("does-not-exist.json")
    assertThatThrownBy { loader.load(missing) }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("does not exist")
  }

  /**
   * Verifies unsupported schema versions are rejected during validation.
   */
  @Test
  fun `rejects unsupported schema version`() {
    val unsupported = validSnapshotJson().replace("\"schemaVersion\": \"1.0\"", "\"schemaVersion\": \"2.0\"")
    assertThatThrownBy { loader.load(unsupported) }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("Unsupported snapshot schemaVersion")
  }

  /**
   * Verifies duplicate sequence numbers in timeline events fail validation.
   */
  @Test
  fun `rejects duplicate timeline sequence numbers`() {
    val duplicateSeq = validSnapshotJson().replace("\"seq\": 3,", "\"seq\": 2,")
    assertThatThrownBy { loader.load(duplicateSeq) }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("Duplicate timeline event seq")
  }

  /**
   * Verifies dependency call events missing `beanClass` fail validation.
   */
  @Test
  fun `rejects dependency call missing beanClass`() {
    val missingBean = validSnapshotJson()
      .replace("\"beanClass\": \"io.crashplay.replay.fixture.DiscountRepository\",", "")
    assertThatThrownBy { loader.load(missingBean) }
      .isInstanceOf(SnapshotLoadException::class.java)
      .hasMessageContaining("missing beanClass")
  }
}
