# 09 — CrashPlay Database Schema, Snapshot Format & API Contracts

> **Purpose:** Concrete data models and API contracts for **PostgreSQL**, **S3/MinIO**, **Agent Ingestion**, and **Web IDE WebSocket Debugging** so backend and frontend engineers can build in parallel.

---

## 1. PostgreSQL Schema (`crashplay-server`, MyBatis + Flyway V1)

> **Conventions:** All lookup/status enums use `type_group` + `type` (`INT` foreign keys). All foreign keys use explicit `ALTER TABLE ... ADD CONSTRAINT <table>_<column>_fk` naming, and all tables/columns include `COMMENT ON` documentation. See [V1__init_crashplay_schema.sql](../backend/crashplay-server/src/main/resources/db/migration/V1__init_crashplay_schema.sql) for the full executable DDL and seed data.

Core tables:
- `type_group` & `type` — Lookup categories (`Crash Issue Status`, `Runtime Environment`, `Build Artifact Type`, `Build Tool`, `Replay Session Status`, `Git Provider`), using sequential IDs `1..20` tracked in [type-registry.csv](./type-registry.csv)
- `users` — CrashPlay portal users (`id`, `email`, `full_name`)
- `projects` — Onboarded services (`id`, `name`, `slug`, `api_key_hash`, `git_provider_id`, `git_repo_url`, `default_branch`)
- `crash_issues` — Deduplicated issue groups by SHA-256 `fingerprint` (`status_id` → `type`, `exception_type` kept as `VARCHAR(255)` for arbitrary runtime exceptions)
- `storage_objects` — Central S3/MinIO object registry (`bucket_name`, `object_key`, `size_bytes`, `content_type`, `compression`, `checksum_sha256`, `storage_region`)
- `crash_snapshots` — Individual crash occurrences (`environment_id` → `type`, `git_commit_sha`, `trace_id`, `storage_object_id` → `storage_objects`, `replay_ready`, `tags` JSONB)
- `build_artifacts` — Maps `git_commit_sha` → compiled artifact (`artifact_type_id`, `build_tool_id` → `type`)
- `recording_rules` — Remote dashboard rules allowing the agent to record unannotated methods without code changes or redeploys (`capture_lines` JSONB, `enabled`, `expires_at`)
- `replay_sessions` — Active/historical Web IDE debug sessions (`snapshot_id`, `user_id` → `users`, `sandbox_pod_id` runtime pod/container ID, `status_id` → `type`)

---

## 2. S3 Snapshot Payload Contract (`snapshot-v1.json.zst`)

```json
{
  "schemaVersion": "1.0",
  "snapshotId": "01JXYZ...",
  "environment": "production",
  "service": "checkout-api",
  "gitCommitSha": "a1b2c3d4e5f6",
  "occurredAt": "2026-12-28T11:30:00.123Z",
  "tags": {
    "customerId": "CUST_9981",
    "thread": "http-nio-8080-exec-14"
  },
  "exception": {
    "type": "java.lang.NullPointerException",
    "message": "Cannot invoke \"Discount.applyTo(Invoice)\" because \"primaryDiscount\" is null",
    "className": "com.acme.orders.OrderBillingService",
    "methodName": "generateOrderInvoice",
    "fileName": "OrderBillingService.kt",
    "lineNumber": 175,
    "stackTrace": [
      "com.acme.orders.OrderBillingService.generateOrderInvoice(OrderBillingService.kt:175)",
      "com.acme.orders.OrderBillingService.processPendingInvoices(OrderBillingService.kt:84)"
    ]
  },
  "invocation": {
    "className": "com.acme.orders.OrderBillingService",
    "methodName": "generateOrderInvoice",
    "descriptor": "(Lcom/acme/orders/Order;)V",
    "thisBefore": {
      "__type": "com.acme.orders.OrderBillingService",
      "fields": {
        "lookupIds": { "__type": "java.util.List", "value": [] },
        "billingProfileIds": { "__type": "java.util.List", "value": [901, 902] }
      }
    },
    "args": [
      {
        "index": 0,
        "name": "order",
        "type": "com.acme.orders.Order",
        "value": {
          "id": 42,
          "tierId": 5,
          "shippingAddress": {
            "id": 101
          }
        }
      }
    ],
    "thisAfter": {
      "fields": {
        "lookupIds": { "__type": "java.util.List", "value": [101] },
        "billingProfileIds": { "__type": "java.util.List", "value": [901, 902] }
      }
    }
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
      "beanClass": "com.acme.orders.DiscountRepository",
      "methodName": "findActiveDiscounts",
      "descriptor": "(Ljava/util/List;Ljava/lang/Long;)Ljava/util/List;",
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
      "kind": "EXCEPTION_THROWN",
      "lineNumber": 175,
      "localsAtCrash": {
        "primaryDiscount": null,
        "tierId": 5
      },
      "timestampOffsetMs": 17
    }
  ],
  "redactionsApplied": [
    { "path": "args[0].value.customerSsn", "strategy": "HASH_TOKEN" }
  ]
}
```

---

## 3. Core API & WebSocket Contracts

### A. Agent → Collector APIs
1. **`POST /api/v1/ingest`**
   - Headers: `X-CrashPlay-Key`, `Content-Encoding: zstd`, `Content-Type: application/json`
   - Body: `snapshot-v1.json.zst`
   - Response: `202 Accepted` `{ "snapshotId": "...", "issueId": "..." }`
2. **`GET /api/v1/agent/rules?service=checkout-api`** (Polled every 30s by Agent)
   - Returns active dynamic `recording_rules` + PII redaction pattern updates.

### B. Web Portal REST APIs
- `GET /api/v1/projects/{slug}/issues` — List grouped crashes sorted by `last_seen_at`
- `GET /api/v1/snapshots/{snapshotId}` — Return parsed timeline, `args`, `thisBefore`, `dependencyCalls`
- `GET /api/v1/snapshots/{snapshotId}/source?file=...` — Fetch source file from Git at `git_commit_sha`
- `GET /api/v1/snapshots/{snapshotId}/junit-export` — Download standalone JUnit replay test class

### C. Web IDE Live Debug WebSocket (`/ws/replay/{sessionId}`)

**Client → Server Commands:**
```json
{ "type": "START_REPLAY", "snapshotId": "01JXYZ...", "breakpoints": [120, 152, 175] }
{ "type": "SET_BREAKPOINTS", "file": "OrderBillingService.kt", "lines": [120, 175] }
{ "type": "STEP_OVER" }
{ "type": "STEP_INTO" }
{ "type": "RESUME" }
{ "type": "EVALUATE", "expression": "this.billingProfileIds" }
{ "type": "PATCH_AND_RERUN", "file": "OrderBillingService.kt", "content": "...", "customStubs": [] }
```

**Server → Client Events:**
```json
{ "type": "SESSION_READY", "commitSha": "a1b2c3d4e5f6", "sandboxWarmMs": 420 }
{
  "type": "PAUSED",
  "reason": "BREAKPOINT",
  "file": "OrderBillingService.kt",
  "line": 120,
  "locals": { "order": { "id": 42 } },
  "thisFields": { "lookupIds": [], "billingProfileIds": [901, 902] },
  "callStack": ["generateOrderInvoice:120", "processPendingInvoices:84"]
}
{
  "type": "STUB_CALL_HIT",
  "seq": 2,
  "target": "DiscountRepository.findActiveDiscounts",
  "args": [[101], 5],
  "returned": []
}
{
  "type": "STUB_MISS_DIFF",
  "target": "DiscountRepository.findActiveDiscounts",
  "expectedArgs": [[101], 5],
  "actualArgs": [[901, 902], 5],
  "message": "Your code edit changed the arguments passed to findActiveDiscounts()!"
}
{ "type": "REPLAY_FINISHED", "status": "SUCCEEDED", "durationMs": 28, "exception": null }
```
