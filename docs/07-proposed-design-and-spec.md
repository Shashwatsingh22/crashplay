# 07 — CrashPlay Proposed Design Specification (Annotation + Commit-Pinned Replay IDE)

> This document captures the **agreed core approach for CrashPlay** combining opt-in `@CrashPlay` annotations, exception-only persistence, test-style auto-mocked replay, Git commit-ID code synchronization, and a Web IDE / Local IDE debugging experience.

---

## 1. End-to-End Design Pillars

### Pillar 1: Annotation-Driven Opt-In (`@CrashPlay`)
Developers annotate classes or methods that hold complex business logic (e.g., `OrderBillingService` or `generateOrderInvoice`).

```kotlin
@Service
@CrashPlay(
    captureThis = true,
    captureDependencies = true,
    maxBufferBytes = 1024 * 1024 // 1 MB cap per request
)
class OrderBillingService(...) {

    fun processPendingInvoices(...) {
        // Internal `this.generateOrderInvoice(...)` call!
        generateOrderInvoice(...)
    }

    fun generateOrderInvoice(order: Order) { ... }
}
```

#### Critical Implementation Rule: Bytecode Agent > Spring AOP
- **Why:** In the example above, `processPendingInvoices()` calls `generateOrderInvoice()` inside the same class (`this.`). Standard Spring AOP (`@Aspect`) proxies **cannot** intercept internal self-invocations.
- **Solution:** A lightweight **ByteBuddy Java Agent** scans for `@CrashPlay` at class load time and instruments the bytecode directly—catching both external bean calls and internal `this.` calls, while keeping unannotated classes at **0% overhead**.
- **Bonus:** Also support remote config rules (`className#methodName`) from the portal so teams can enable recording temporarily on unannotated methods without a code deploy.

---

### Pillar 2: Buffer Per Request → Save to DB Only on Exception
To capture data *before* Line 175 crashes (like Line 120 and `findActiveDiscounts()` at Line 135), recording happens in two stages:

1. **During Execution (RAM Only — Zero DB Writes):**
   - Entering a `@CrashPlay` method opens/attaches a `ThreadLocal` (and Coroutine `ThreadContextElement`) **Recording Buffer**.
   - Records:
     - Method entry `args` + `thisBefore` field snapshot.
     - Every outbound call made inside that scope (Spring Data `Repository`, JDBC, `RestTemplate`/`WebClient`, `Clock`/`UUID`) with `(target, args, returnValue, error)`.
     - Optional line checkpoints (e.g., field mutations like `this.lookupIds` or enabled debug checkpoints).
2. **At Method Exit:**
   - **Success:** Buffer is cleared/recycled immediately. Nothing is serialized to JSON or sent to the database.
   - **Exception Thrown:** Buffer + exception stack trace + current `thisAfter` + active frame locals are PII-redacted and pushed asynchronously to the Collector DB.

---

### Pillar 3: Auto-Mocked Replay ("Unit-Test Style Execution")
When the developer opens a crash in the Portal and clicks **Replay**:

| Captured Item | How Replay Uses It | Why |
| :--- | :--- | :--- |
| **`args` & `thisBefore`** | Deserialized & hydrated into the real service instance (via **Objenesis** + field injection). | Reconstructs exact starting object state without booting the whole Spring app. |
| **Internal Dependency Calls (`findActiveDiscounts`, APIs)** | Auto-wrapped in **Mock/Stub Proxies** (`Mockito` / `ByteBuddy`) seeded with the recorded `(args -> returnValue)` pairs. | Eliminates need to copy prod DB rows or hit live external APIs. |
| **Local Variables (`primaryDiscount`, loop vars)** | **Re-computed live** as the method runs inside the Replay JVM! | Allows stepping line-by-line and seeing updated values if code is edited. |

---

### Pillar 4: Commit-ID Pinning & Client Codebase Sync
To guarantee that **line numbers (e.g., Line 120, 152, 175) and DTO/Entity models never drift** between production and replay:

1. **Build-Time Commit Stamping:**
   - CI/Gradle/Maven injects `gitCommitSha`, `repoUrl`, `branch`, and `artifactVersion` into the production build (`META-INF/build-info.properties` or env var `APP_GIT_COMMIT`).
   - Every exception snapshot stored in the Collector DB carries `"gitCommitSha": "a1b2c3d4..."`.
2. **Git Integration (GitHub / GitLab / Bitbucket):**
   - The Debugger Portal connects to the client's Git repo (via OAuth App / Read-Only Deploy Token).
   - When opening a crash from commit `a1b2c3d4...`, the Web IDE fetches the exact file tree at `a1b2c3d4...`—ensuring Line 175 in the viewer is **identical** to the Line 175 running in prod.
3. **Artifact / Classpath Resolution for Live Replay:**
   - Raw source files alone cannot execute Kotlin/Java code without compiled dependencies (JARs) and matching compiled models (`Order`, `Discount`).
   - **Recommended Flow:**
     - **Option A (Fastest — Artifact/Image Registry Hook):** CI pushes the compiled fat-JAR or Docker image tagged with `gitCommitSha` (or a slim app-classes JAR). The Replay Sandbox pulls/caches that exact artifact by `gitCommitSha`.
     - **Option B (Git Checkout + Cached Build):** Replay Sandbox maintains a warm shallow Git clone + Gradle/Maven dependency cache, checks out `gitCommitSha`, and compiles once.
   - **Live Fix Testing ("Edit & Re-Run"):** When the developer edits Line 120 inside the Web IDE, only that single `.kt`/`.java` file is incrementally compiled against the cached `gitCommitSha` classpath and hot-swapped into the Replay Sandbox JVM (`Instrumentation.retransformClasses` or fresh child `URLClassLoader`) in ~1–2 seconds.

---

### Pillar 5: Dashboard with Web IDE & Debugger Breakpoints
Instead of only static stack traces, the Dashboard embeds a **Monaco-based Web IDE** backed by a **JDI (Java Debug Interface / JDWP) Replay Controller**:

```mermaid
flowchart LR
    UI["Web Dashboard (Monaco IDE)\n• Code at exact gitCommitSha\n• Gutter Breakpoints (Ln 120, 152, 175)\n• Variable Watch & Step Controls"]
    Ctrl["Replay Debug Controller\n(JDWP / JDI Bridge via WebSocket)"]
    JVM["Isolated Replay JVM Sandbox\n(-agentlib:jdwp + Objenesis + Recorded Stubs)"]

    UI <-->|"WebSocket: setBreakpoint, stepOver, eval, vars"| Ctrl
    Ctrl <-->|"JDWP Socket"| JVM
```

#### What the Developer Can Do in the Web IDE:
1. **Set Real Breakpoints** on Line 120, Line 152, and Line 175 (safe because execution runs inside the isolated Replay Sandbox JVM, **not** production!).
2. **Play / Pause / Step Over / Step Into** through `generateOrderInvoice` using real production `order` inputs and stubbed `findActiveDiscounts()`.
3. **Inspect Variables & Evaluate Expressions** at any paused line (e.g., compare `this.lookupIds` vs `this.billingProfileIds` at Line 120).
4. **Modify Code & Re-Run:** Change Line 120 in the Web IDE to `this.billingProfileIds` and click **Re-Run** (with Stub-Miss Diff alerts or Read-Only Replica fallback if `findActiveDiscounts()` args change).
5. **Or "Open in IntelliJ":** 1-click export/sync into local IntelliJ IDEA for teams that prefer native desktop debugging.

---

## 2. Subtle Edge Cases to Keep in Mind During Implementation

1. **Private/Lambda/Inline Kotlin Functions:** Kotlin `inline` functions and `.map { ... }` lambdas compile to synthetic bytecode/line tables; the JDI/JDWP debug bridge handles source-map (`SMAP`) mapping naturally when compiled with standard Kotlin debug info (`-g` / default).
2. **Model Changes Between Commits:** Because replay always loads the **exact `gitCommitSha` artifact/code**, `Order` and `Discount` schemas always match the serialized snapshot JSON cleanly (zero deserialization mismatch errors!).
3. **Stub Matching When Code Changes:** If editing Line 120 changes the arguments passed to `findActiveDiscounts(...)`, the Stub Proxy must gracefully surface a **Stub Miss Diff** (showing old prod args vs. new fixed args) rather than silently returning `null` or crashing weirdly.
