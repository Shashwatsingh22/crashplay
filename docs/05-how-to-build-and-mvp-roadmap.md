# 05 — How to Build & Phased MVP Roadmap

## 1. Build Philosophy: De-Risk the Hardest Pieces First

Do **not** start by building a full SaaS web dashboard or multi-language support. Start by proving the hardest technical loop end-to-end on a single JVM Spring Boot app:

> **Exception happens in Spring Boot service → Flight Recorder captures args + `this` + JPA repository return values → Replay Runner re-executes that single method locally in JUnit/IntelliJ with zero live DB required.**

---

## 2. Phased Implementation Plan

### Phase 0: Core Engine Proof-of-Concept (Weeks 1–3)
**Goal:** Prove deterministic capture + replay on a real Kotlin/Java Spring Boot service (such as `OrderBillingService` in a sample `checkout-api` app).
- **Deliverables:**
  1. Minimal **Java Agent (`-javaagent:flight-recorder.jar`)** using ByteBuddy:
     - Intercepts `@Service` methods (including internal self-invocations) and Spring Data `Repository` methods.
     - ThreadLocal ring buffer storing `MethodEnter` + `DependencyIO` events.
     - Uncaught exception hook that dumps `snapshot.json` to disk/console.
  2. **Lazy-Safe Serializer:** Cycle guard (`IdentityHashMap`) + Hibernate proxy check + depth limit.
  3. **Local Replay Runner (`replay-cli` / JUnit extension):**
     - Reads `snapshot.json`, hydrates service instance via Objenesis, stubs `Repository` calls via Mockito/ByteBuddy, invokes target method.
- **Exit Criteria:** Deliberately throw an NPE after a wrong field assignment + DB query, capture `snapshot.json`, and reproduce the exact NPE offline in a standalone JUnit test with **no Postgres/Docker running**.

### Phase 1: MVP — Self-Hosted Collector + Web Timeline UI (Weeks 4–8)
**Goal:** Turn the PoC into a Sentry-like team workflow safe for staging/production.
- **Deliverables:**
  1. **In-Agent PII Redaction & Budget Caps:** Regex + `@Sensitive` annotation masking + max 2 MB buffer cap + async background sender (`ArrayBlockingQueue`, fail-open).
  2. **Kotlin Coroutines & Reactor Context Propagation:** `ThreadContextElement` so async/suspend flows don't drop traces.
  3. **Collector Service + Storage:** REST/gRPC ingestion API storing indexed metadata in **PostgreSQL** and Zstd-compressed snapshots in **MinIO/S3**.
  4. **Web UI (Next.js):**
     - Issue list grouped by `(exceptionType, className, methodName, lineNumber)`.
     - **Execution Timeline View:** Shows method entry args → `this` before/after → each DB/HTTP call (`findActiveDiscounts` args & rows) → crash stack trace.
     - **"Download as JUnit Replay Test" button:** Generates a copy-pasteable/downloadable test file pre-loaded with the snapshot JSON.

### Phase 2: 1-Click IntelliJ Plugin & "Edit-and-Replay" (Weeks 9–14)
**Goal:** Eliminate manual copy-pasting; bring 1-click replay directly into the developer's IDE.
- **Deliverables:**
  1. **IntelliJ IDEA Platform Plugin (Kotlin):**
     - Shows production crash notifications inside the IDE gutter (next to Line 175).
     - Click **"Debug with Prod Snapshot"** → fetches snapshot from Collector → auto-launches local JUnit/Replay harness with IDE debugger attached and breakpoint set at the crash line.
     - Handles **Stub Miss Diffs** cleanly when developer edits Line 120 (`lookupIds` → `billingProfileIds`).
  2. **Dynamic Probe Mode (Live Agent Control):**
     - Allow developer to enable "Line-by-Line Local Variable Capture" on a specific class/method in prod via polling/WebSocket config without restarting the JVM (`Instrumentation.retransformClasses`).

### Phase 3: Cloud Sandbox Replay ("Live on the Fly") & Enterprise Scale (Weeks 15+)
**Goal:** Allow developers (or AI coding agents!) to replay and verify fixes directly in the browser without local setup.
- **Deliverables:**
  1. **Ephemeral Replay Sandbox Workers:** Containerized JVM runner synced with Git commit/artifact JARs + strict network/DB write kill-switch.
  2. **Browser Code Editor + Hot-Swap Replay:** Edit a method in Monaco Editor, compile single class (`javac`/`kotlinc` incremental), hot-swap into sandbox JVM, and re-run against the recorded production snapshot in <3 seconds.
  3. **Optional Read-Only Shadow DB Proxy:** Forward `SELECT` queries on stub-miss (after a code fix changes query args) to a scrubbed read-only replica.
  4. **AI Root-Cause Co-Pilot:** Feed the exact `snapshot.json` (which includes `this`, `args`, and `findActiveDiscounts` return values!) to an LLM so it can pinpoint Line 120 automatically instead of guessing from a stack trace alone.

---

## 3. Concrete Replay Flow (Generic E-Commerce Example)

Once Phase 2 is built, here is the developer experience for `OrderBillingService`:

1. **11:30 AM — Prod Crash:** Line 175 throws `NullPointerException` (`primaryDiscount` is null).
2. **11:30:01 AM — Automatic Capture:** Agent flushes the ring buffer for that request to the self-hosted Collector (with PII masked).
3. **11:31 AM — Developer Opens Dashboard / IntelliJ:**
   - Sees `generateOrderInvoice` crashed at Line 175.
   - Timeline immediately reveals: `DiscountRepository.findActiveDiscounts(ids=[101], tierId=5)` returned `[]`.
   - Clicks **"Debug Locally in IntelliJ"**.
4. **11:31:15 AM — Instant Local Breakpoint:** IntelliJ pauses right inside `generateOrderInvoice` with real prod `order` data and stubbed `findActiveDiscounts`.
5. **11:32 AM — Fix & Verify:** Developer inspects `this.lookupIds` vs `this.billingProfileIds`, fixes Line 120 (`this.billingProfileIds`), clicks **Re-Run** → Replay detects `findActiveDiscounts` is now called with `[901, 902]` (or queries read-only replica), `primaryDiscount` is non-null, and execution succeeds!

**Total time to root cause & verify:** **~2 minutes** instead of hours of manual prod DB mocking.
