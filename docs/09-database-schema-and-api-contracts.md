# 09 — CrashPlay Database Schema, Snapshot Format & API Contracts

> **Purpose:** Concrete data models and API contracts for **PostgreSQL**, **S3/MinIO**, **Agent Ingestion**, and **Web IDE WebSocket Debugging** so backend and frontend engineers can build in parallel.

---

## 1. PostgreSQL Schema (`crashplay-server`)

```sql
-- 1. Projects / Services onboarded to CrashPlay
CREATE TABLE projects (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name            VARCHAR(120) NOT NULL,
    slug            VARCHAR(120) UNIQUE NOT NULL,
    api_key_hash    VARCHAR(128) NOT NULL,
    git_provider    VARCHAR(32),               -- 'GITHUB' | 'GITLAB' | 'BITBUCKET'
    git_repo_url    TEXT,
    default_branch  VARCHAR(64) DEFAULT 'main',
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 2. Grouped Crash Issues (like Sentry Issue grouping)
CREATE TABLE crash_issues (
    id               UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id       UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    fingerprint      VARCHAR(64) NOT NULL,     -- sha256(service + exceptionType + class + method + line)
    exception_type   VARCHAR(255) NOT NULL,    -- e.g., java.lang.NullPointerException
    exception_msg    TEXT,
    class_name       VARCHAR(500) NOT NULL,
    method_name      VARCHAR(255) NOT NULL,
    line_number      INT NOT NULL,
    status           VARCHAR(32) NOT NULL DEFAULT 'OPEN', -- 'OPEN' | 'RESOLVED' | 'IGNORED'
    occurrence_count BIGINT NOT NULL DEFAULT 1,
    first_seen_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_seen_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (project_id, fingerprint)
);

-- 3. Individual Captured Crash Snapshots (Metadata in PG, Heavy Blob in S3)
CREATE TABLE crash_snapshots (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    issue_id        UUID NOT NULL REFERENCES crash_issues(id) ON DELETE CASCADE,
    environment     VARCHAR(64) NOT NULL,      -- 'production' | 'staging'
    service_name    VARCHAR(120) NOT NULL,
    git_commit_sha  VARCHAR(64) NOT NULL,      -- Exact commit running in prod!
    trace_id        VARCHAR(64),
    s3_blob_key     TEXT NOT NULL,             -- e.g. snapshots/{projectId}/{id}.json.zst
    payload_bytes   INT NOT NULL,
    replay_ready    BOOLEAN NOT NULL DEFAULT true,
    tags            JSONB NOT NULL DEFAULT '{}'::jsonb, -- e.g. {"clientId": "123", "userId": "u1"}
    occurred_at     TIMESTAMPTZ NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_snapshots_issue_time ON crash_snapshots (issue_id, occurred_at DESC);
CREATE INDEX idx_snapshots_commit ON crash_snapshots (project_id, git_commit_sha);
CREATE INDEX idx_snapshots_tags_gin ON crash_snapshots USING GIN (tags);

-- 4. Build Artifacts / Classpath Registry (links git_commit_sha -> JAR/Docker for Replay)
CREATE TABLE build_artifacts (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    git_commit_sha  VARCHAR(64) NOT NULL,
    artifact_type   VARCHAR(32) NOT NULL,      -- 'DOCKER_IMAGE' | 'FAT_JAR' | 'GIT_SOURCE'
    artifact_uri    TEXT NOT NULL,             -- e.g. ecr.../api:a1b2c3d4 or s3://.../app.jar
    build_tool      VARCHAR(32),               -- 'GRADLE' | 'MAVEN'
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (project_id, git_commit_sha, artifact_type)
);

-- 5. Dynamic Remote Recording Rules (opt-in extra methods without redeploy)
CREATE TABLE recording_rules (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    class_pattern   VARCHAR(500) NOT NULL,
    method_pattern  VARCHAR(255) NOT NULL,
    capture_lines   INT[] DEFAULT '{}',        -- Optional line numbers for extra local var probes
    enabled         BOOLEAN NOT NULL DEFAULT true,
    expires_at      TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 6. Active & Historical Web IDE Replay Sessions
CREATE TABLE replay_sessions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    snapshot_id     UUID NOT NULL REFERENCES crash_snapshots(id) ON DELETE CASCADE,
    user_id         VARCHAR(128) NOT NULL,
    sandbox_pod_id  VARCHAR(128),
    status          VARCHAR(32) NOT NULL,      -- 'STARTING' | 'PAUSED' | 'RUNNING' | 'COMPLETED' | 'FAILED'
    modified_files  JSONB DEFAULT '{}'::jsonb, -- Optional patched code tested in session
    custom_stubs    JSONB DEFAULT '[]'::jsonb, -- User-edited mock return values
    started_at      TIMESTAMPTZ NOT NULL DEFAULT now(),
    ended_at        TIMESTAMPTZ
);
```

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
