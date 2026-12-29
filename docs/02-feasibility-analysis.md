# 02 — Feasibility Analysis & Hard Engineering Challenges

## 1. Verdict: Is This Product Feasible?

**Yes — conditionally.**

- **Not Feasible:** Continuous, instruction-by-instruction time-travel recording in production JVM workloads (causes 10x–100x slowdown, massive RAM/disk bloat, and conflicts with JIT/GC).
- **Highly Feasible:** **Exception-Triggered, Scoped Boundary Record-and-Replay**. By recording only *method boundaries*, *selective line checkpoints*, and *external I/O boundaries (DB, HTTP, Cache, Queue)* into a bounded **in-memory per-request Flight Recorder ring buffer**—and persisting to DB **only when an exception fires**—steady-state production overhead can be kept within **~1%–5% CPU** and bounded RAM.

---

## 2. Six Hard Technical Problems (And How to Solve Them)

An AI or engineering team building this product **must** solve these six problems up front; ignoring any one of them causes production outages or unusable replays.

### Problem A: Causal Root Cause Happens *Before* the Exception Line
In our example, the bug occurs at Line 120 (`this.lookupIds = ...`), the wrong DB query runs at Line 135 (`findActiveDiscounts()`), Line 152 produces `null`, and the crash only happens at Line 175.
- **Why naive crash capture fails:** By the time the `NullPointerException` is caught at Line 175, the JVM stack frame only holds current references—it does not know what `findActiveDiscounts()` returned 40 lines earlier if that intermediate list was discarded, nor what `this.lookupIds` looked like before later mutations.
- **Solution:** Use a **per-request / per-thread Flight Recorder Ring Buffer** that logs:
  1. Method entry arguments & shallow/medium snapshot of `this`.
  2. Every outbound dependency call (`findActiveDiscounts(...)` args + return value + duration).
  3. Periodic or bytecode-instrumented **local variable checkpoints** (on-demand or configured for critical packages).
  4. Flush the entire ring buffer on uncaught/target exception.

### Problem B: Internal Self-Invocation (`ClassA.method1()` → `ClassA.method2()`)
In our example:
`OrderBillingService.processPendingInvoices()` calls `generateOrderInvoice()` **inside the same class**.
- **Why Spring AOP fails:** Spring AOP uses dynamic proxies (`CGLIB`/`JDK Proxy`). Internal `this.generateOrderInvoice()` calls **bypass the Spring proxy completely**, so Spring `@Aspect` interceptors never fire!
- **Solution:** Must use **Bytecode Instrumentation** via a Java Agent (`java.lang.instrument` + **ByteBuddy** or **ASM**), which rewrites the bytecode of the class itself at load time or runtime—catching *every* method call regardless of `private`, `protected`, `final`, or `this.` self-invocation.

### Problem C: Safety of "Re-Executing Live on the Fly"
Executing a production method "live on the fly" inside a live production pod is extremely dangerous if:
- It writes duplicate financial/order records to the production DB (`INSERT`/`UPDATE`).
- It triggers real downstream APIs (payment gateways/emails/webhooks).
- An infinite loop or OOM in the debug replay crashes the production server serving real users.
- **Solution:** **Never run debug replays inside live prod request threads with live side effects.** Instead:
  1. **Isolated Replay Sandbox (Cloud or Local IDE):** Spin up an ephemeral sandbox JVM / container (or developer's local IntelliJ JVM) loaded with the exact build version (`gitCommitSha` / artifact hash) and inject **Recorded Dependency Stubs** so every DB call and HTTP call returns the saved production data without touching prod infrastructure.
  2. **Optional Prod-Side "Dry-Run Worker":** If executed in the cloud, run it on an isolated non-serving debug pod with **all outbound network/DB writes blocked at the agent/network layer**.

### Problem D: What Happens When the Developer Fixes the Bug and Replays?
This is the **single subtlest edge case** in record-and-replay debugging:
- Originally, Line 120 set `this.lookupIds` to the shipping address ID, so `findActiveDiscounts([101], 5)` was recorded in the snapshot.
- Now, the developer edits Line 120 to use `this.billingProfileIds` and clicks **"Replay with Fix"**.
- During replay, the code now calls `findActiveDiscounts([901, 902], 5)`—which has **different arguments** than what was recorded! A strict mock/stub matcher will say: *"No recorded stub found for `findActiveDiscounts([901, 902], 5)`."*
- **Solution (3-Tier Fallback Strategy):**
  1. **Tier 1 — Argument Diff Insight (Immediate Win!):** Even before querying anything, the replay engine highlights: *"With your fix, `findActiveDiscounts` is now called with `[901, 902]` instead of `[101]`."* Often this alone confirms the bug fix!
  2. **Tier 2 — Interactive Mock Editor:** Allow the developer in the UI/IDE to supply or edit the stubbed return value for the new query args.
  3. **Tier 3 — Read-Only Replica Proxy (Optional Enterprise Mode):** For `SELECT`-only DB queries that miss the recorded stub cache during a replay, optionally proxy the `SELECT` query to a **read-only analytics/staging/scrubbed replica** (strictly blocking `INSERT`/`UPDATE`/`DELETE`).

### Problem E: Hibernate / JPA Lazy Proxies & Object Serialization Overhead
In Spring/Kotlin services, entities like `order.shippingAddress` often contain Hibernate lazy-loading proxies (`ByteBuddyInterceptor`), circular bidirectional references (`Order` → `OrderItems` → `Order`), and huge object graphs.
- **Danger:** A naive `ObjectMapper.writeValueAsString(order)` during method entry can:
  1. Trigger **dozens of unintended SQL `SELECT` queries** (lazy initialization) that wouldn't have happened in normal execution!
  2. Cause `StackOverflowError` on circular graphs or serialize 50 MB of unrelated entity graphs.
- **Solution:** Custom **Proxy-Safe, Depth-Bounded Serializer**:
  - Check `Hibernate.isInitialized(obj)` (or proxy class check) before traversing; if uninitialized, record `"<LazyProxy: uninitialized>"` instead of triggering a DB query!
  - Track object identity (`IdentityHashMap`) to break cycles with `$ref` pointers.
  - Enforce hard limits: max recursion depth (e.g., 5), max collection items (e.g., 100), max payload budget per request (e.g., 2 MB).

### Problem F: PII, Compliance & Enterprise Security
In enterprise environments (credit cards, SSNs, tax IDs, tokens, passwords), storing raw production variables in a debugger DB violates PCI-DSS / SOC2 / GDPR data governance.
- **Solution:** **In-Agent PII Redaction Pipeline** *before* data leaves the application JVM:
  - Annotation-based (`@Sensitive`, `@Mask`) + field-name heuristics (`*ssn*`, `*card*`, `*token*`, `*secret*`, `*password*`, `*accountNo*`) + regex patterns (JWTs, credit cards, emails/phones).
  - Option for **On-Premise / VPC-Only Collector** so raw snapshots never leave the customer's AWS/VPC boundary.
  - Optional deterministic tokenization (e.g., `TOKEN_HASH_8f3a`) so equality checks (`a == b`) still behave identically during replay without exposing real PII!

---

## 3. Performance & Overhead Budget (Target SLAs)

| Metric | Acceptable Production Budget | How Achieved |
| :--- | :--- | :--- |
| **Happy-Path Latency Impact** | `< 1–2 ms` per request (P99) | Recording happens in pre-allocated/pooled in-memory buffers; zero synchronous network I/O or JSON formatting on happy path. |
| **CPU Overhead** | `< 3%–5%` steady state | Instrument only application packages (`com.company.*`) + I/O boundaries, never JDK/library internals; capture object references lazily or shallow-copy primitives/DTOs. |
| **Memory Overhead** | Bounded (e.g., `< 64 MB` total ring pool) | Per-request cap (e.g., 512 KB–2 MB) + LRU eviction if concurrent requests spike. |
| **Error-Path Impact** | `< 5 ms` on request thread | On exception, hand off buffer reference to a background daemon thread/ring queue; if queue is full, drop gracefully (fail-open, never crash prod app). |

---

## 4. Feasibility Summary by Language/Runtime

| Runtime | Feasibility | Why |
| :--- | :--- | :--- |
| **JVM (Java / Kotlin)** | **Highest (Best MVP)** | Mature `java.lang.instrument` + ByteBuddy bytecode manipulation, rich reflection/type metadata, standardized JDBC/Spring Data boundaries. |
| **Node.js / TypeScript** | **High** | `AsyncLocalStorage` for request context, V8 Inspector/AST transforms for method wrapping, easy JSON serialization. |
| **.NET (C#)** | **High** | CLR Profiling API / IL rewriting (Harmony / Mono.Cecil), strong type system. |
| **Python** | **Medium-High** | `sys.settrace` is slow, but `sys.monitoring` (Python 3.12+) makes low-overhead call/exception hooks very viable. |
| **Go / Rust** | **Low-Medium** | Compiled native binaries lack safe runtime bytecode injection; requires compile-time AST/macro codegen or eBPF/DWARF. |
