# 04 — Solution Architecture

## 1. High-Level System Overview

The system has **four main subsystems**:

1. **In-App Flight Recorder Agent** (runs inside the production JVM)
2. **Ingestion & Redaction Collector** (receives, validates, indexes, and stores crash recordings)
3. **Web Control Plane & Timeline UI** (Sentry-like crash explorer + variable timeline + live code viewer)
4. **Deterministic Replay Engine** (runs locally inside IntelliJ IDEA or in an isolated Cloud Sandbox container)

```mermaid
flowchart LR
    subgraph ProdJVM["Production JVM (Spring Boot / Kotlin / Java)"]
        App["Service Code\n(e.g. OrderBillingService)"]
        Agent["ByteBuddy Java Agent\n(Method + I/O Interceptors)"]
        Ring["Per-Request Flight Recorder\n(In-Memory Ring Buffer)"]
        Redactor["PII Redactor &\nLazy-Safe Serializer"]
        Sender["Async Background\nDispatcher"]

        App <--> Agent
        Agent -->|"Record entry, checkpoints, I/O"| Ring
        Ring -->|"Happy path: drop"| Drop(("Discarded"))
        Ring -->|"Exception thrown!"| Redactor --> Sender
    end

    subgraph Backend["Debugger Backend (VPC / Cloud)"]
        Collector["Ingestion API\n(HTTP/gRPC + Auth)"]
        MetaDB[("PostgreSQL\n(Events, Grouping, Rules)")]
        BlobStore[("S3 / MinIO\n(Zstd Execution Snapshots)")]
        WebUI["Web Dashboard\n(Timeline, Diff, Replay UI)"]

        Collector --> MetaDB
        Collector --> BlobStore
        WebUI --> MetaDB
        WebUI --> BlobStore
    end

    subgraph ReplayEnv["Replay Targets"]
        IDE["Developer IDE (IntelliJ Plugin)\nLocal JUnit/Harness + Real Breakpoints"]
        Sandbox["Isolated Cloud Sandbox\n(No-Network / Read-Only Stubbed JVM)"]
    end

    Sender -->|"Async Compressed Payload"| Collector
    BlobStore -->|"Pull Snapshot"| IDE
    BlobStore -->|"Pull Snapshot"| Sandbox
    WebUI <-->|"Trigger & Stream Result"| Sandbox
```

---

## 2. How the Flight Recorder Solves the Example Step-by-Step

Tracing `OrderBillingService -> processPendingInvoices -> generateOrderInvoice`:

```mermaid
sequenceDiagram
    participant Caller as Controller / Job
    participant Svc as OrderBillingService
    participant Repo as DiscountRepository (DB)
    participant Buf as Request Ring Buffer (RAM)
    participant Col as CrashPlay Collector

    Caller->>Svc: processPendingInvoices(customerId, orders)
    Svc->>Buf: [1] MethodEnter(processPendingInvoices, args, thisSnapshot)
    Svc->>Svc: generateOrderInvoice(order) [self-invocation!]
    Note over Svc,Buf: ByteBuddy intercepts even internal `this.` calls
    Svc->>Buf: [2] MethodEnter(generateOrderInvoice, order, thisSnapshot)
    Note over Svc: Line 120: this.lookupIds = listOf(order.shippingAddress!!.id!!)
    Svc->>Buf: [3] Field/Checkpoint(line=120, this.lookupIds=[101])
    Svc->>Repo: findActiveDiscounts(ids=[101], tierId=5)
    Repo-->>Svc: returns [] (wrong/empty rows)
    Repo->>Buf: [4] DependencyIO(findActiveDiscounts, args=[[101], 5], result=[])
    Note over Svc: Line 152: primaryDiscount = null
    Note over Svc: Line 175: primaryDiscount!!.applyTo(invoice) -> throws NullPointerException!
    Svc-->>Buf: [5] ExceptionHook(NPE at line 175, stackTrace, localVars)
    Buf->>Col: Async flush events [1..5] (Zstd compressed + PII redacted)
```

---

## 3. Core Subsystem Details

### 3.1 ByteBuddy Instrumentation & Dynamic Probes
Instead of Spring AOP (which misses private methods and internal `this.method()` calls), a Java Agent instruments target packages (`com.company.*`) using **ByteBuddy**:
1. **Method Boundary Advice (`@Advice.OnMethodEnter` / `@Advice.OnMethodExit`):**
   - Captures method signature, parameters, and a shallow/depth-bounded snapshot of `this` fields before execution.
   - Records exit return value or thrown `Throwable`.
2. **Dependency / I/O Boundary Interceptors:**
   - **Database:** Spring Data `Repository` interfaces, Hibernate `Session`/`EntityManager`, or `DataSource`/`PreparedStatement` proxy (`datasource-proxy`). Captures SQL/method name, bound params, and returned rows/entities.
   - **HTTP / External Clients:** `RestTemplate`, `WebClient`, `Feign`, `OkHttp`. Captures URL, method, status, headers (redacted), and response body.
   - **Non-Deterministic Sources:** `Clock` / `Instant.now()`, `UUID.randomUUID()`, `Random` — recorded so replay is 100% deterministic!
3. **Optional Fine-Grained Checkpoints (Hot-Reloadable):**
   - By default, capture method boundaries + I/O boundaries (lowest overhead).
   - If a class/method has recurring bugs, developers can toggle **"Deep Line Mode"** from the UI, using `Instrumentation.retransformClasses(...)` to inject bytecode local-variable captures at specific lines (e.g., Line 120, Line 152) **without restarting production**.

### 3.2 Per-Request Ring Buffer & Context Propagation
- Stored in a `ThreadLocal<FlightRecorderBuffer>` (plus OpenTelemetry / Reactor / Kotlin Coroutines `ThreadContextElement` propagation so `suspend` functions don't lose their trace buffer!).
- Fixed memory budget per request (e.g., max 256 events or 1 MB serialized size; oldest low-priority events evicted in ring fashion, while root entry + recent I/O are preserved).
- **Lifecycle:**
  - `RequestStart` (HTTP filter / Kafka consumer / `@Scheduled` / Batch job interceptor) → allocates/borrows buffer from an object pool.
  - `RequestEnd (Success)` → `buffer.clear()` and return to pool. Zero network calls, zero DB writes.
  - `Exception Caught / Unhandled` → freeze immutable snapshot, enqueue into a bounded `ArrayBlockingQueue` (e.g., capacity 500), return immediately to app thread.

### 3.3 Proxy-Safe & PII-Safe Serializer
- **Cycle & Depth Guard:** Uses `IdentityHashMap<Object, Integer>` to emit `{"$ref": 3}` on cycles; max depth = 5; max collection elements = 100 (configurable).
- **Hibernate Lazy Proxy Guard:** Checks `Hibernate.isInitialized(value)` (via reflection so agent has no hard Hibernate compile dependency). Uninitialized proxies are serialized as `{"__lazyProxy": true, "type": "Order", "id": 101}` — **never triggering unexpected DB queries**.
- **PII Redaction Rules (Evaluated In-Agent):**
  - Field-name denylist (`password`, `secret`, `token`, `ssn`, `cvv`, `creditCard`, `accountNumber`).
  - Annotation check (`@Sensitive`, `@Pii`).
  - Value regexes (credit cards, JWTs, SSNs).
  - Deterministic hashing mode (`SHA256_PREFIX`) available so equality logic works during replay without leaking plaintext PII.

### 3.4 Snapshot Data Schema (JSON / Protobuf Stored in S3 + Indexed in Postgres)

```json
{
  "snapshotId": "snap_01JXYZ...",
  "service": "checkout-api",
  "environment": "production",
  "gitCommitSha": "a1b2c3d4e5f6",
  "timestamp": "2026-12-28T11:30:00Z",
  "exception": {
    "type": "java.lang.NullPointerException",
    "message": "Cannot invoke ... because 'primaryDiscount' is null",
    "className": "com.acme.orders.OrderBillingService",
    "methodName": "generateOrderInvoice",
    "lineNumber": 175,
    "stackTrace": ["..."]
  },
  "targetInvocation": {
    "className": "OrderBillingService",
    "methodName": "generateOrderInvoice",
    "signature": "(Lcom/acme/orders/Order;)V",
    "thisBefore": {
      "lookupIds": [],
      "billingProfileIds": [901, 902]
    },
    "args": [
      { "name": "order", "type": "Order", "value": { "id": 42, "tierId": 5, "shippingAddress": { "id": 101 } } }
    ],
    "checkpoints": [
      { "line": 120, "fieldsChanged": { "lookupIds": [101] } },
      { "line": 152, "locals": { "primaryDiscount": null } }
    ]
  },
  "dependencyCalls": [
    {
      "seq": 1,
      "kind": "JPA_REPOSITORY",
      "target": "DiscountRepository.findActiveDiscounts",
      "args": [[101], 5],
      "returnValue": [],
      "durationMs": 12
    }
  ]
}
```

### 3.5 Deterministic Replay Engine (How Replay Works)
When the developer clicks **"Replay in IDE"** or **"Run in Sandbox"**:
1. **Version Check:** Verifies local/sandbox `gitCommitSha` matches `snapshot.gitCommitSha` (warns if code drifted, or checks out commit in a temp worktree for sandbox).
2. **State Hydration:**
   - Instantiates `OrderBillingService` using **Objenesis** (no constructor side effects needed!) or Spring lightweight context, and populates its fields from `thisBefore` (`billingProfileIds = [901, 902]`, mocked repository proxies for injected `@Autowired` dependencies).
3. **Stub Wiring:**
   - Each injected bean/repository or static clock/HTTP client is wrapped by a **Replay Stub Dispatcher** backed by `dependencyCalls` (matched by `(target, args)` in sequence order).
4. **Execution Modes:**
   - **Exact Replay:** Runs `generateOrderInvoice(order)`. Immediately reproduces the exact NPE at Line 175 inside the developer's IntelliJ debugger with full step-over / variable watch!
   - **Fix & Re-Run (Hot-Swap / Local Edit):** Developer changes Line 120 to `this.billingProfileIds`.
     - If `findActiveDiscounts([901, 902], 5)` misses the recorded stub `[101], 5`:
       - Replay Engine reports **Stub Miss Diff**: *"Expected args `[[101], 5]`, actual args `[[901, 902], 5]`."*
       - Developer can either inspect that diff (confirming Line 395 fix worked!), supply mock return rows in the Replay UI/IDE, or route `SELECT`-only queries to a safe **Read-Only Staging/Replica DB**!
5. **Security Guardrail:** Outbound network sockets and write SQL (`INSERT`/`UPDATE`/`DELETE`) are hard-blocked inside the Replay Sandbox agent so a replay can **never** mutate external systems.
