# 08 — CrashPlay Detailed Architecture Blueprint (Beginner-to-Builder Guide)

> **Goal of this document:** Explain **CrashPlay** from end to end so clearly that any backend/frontend engineer—or AI coding agent—can understand exactly what each component is, why it exists, what runs where, and how data flows step by step.

---

## 1. The Big Picture (5 Moving Parts)

Think of **CrashPlay** like an airplane's **Black Box + Flight Simulator**:
1. **In Production (The Black Box):** A tiny Java Agent sits inside your app. Whenever an `@CrashPlay` method runs, it quietly writes notes into a temporary memory notebook (RAM). If the request succeeds, it tears up the page. If an exception happens, it sends that page to CrashPlay Server.
2. **CrashPlay Server (The Control Tower):** Stores the crash metadata in **PostgreSQL**, stores the heavy execution snapshot in **S3/MinIO**, and connects to your **Git repo** so it always knows the exact code at the production `gitCommitSha`.
3. **CrashPlay Replay Sandbox (The Flight Simulator):** An isolated Docker JVM container that loads the exact production commit's classes, replaces real databases/APIs with fake **Stubs** pre-filled with the saved production responses, and runs the failing method safely with a real debugger attached (`JDWP`).
4. **CrashPlay Web IDE (The Cockpit):** A Next.js + Monaco Editor dashboard where you view the crash timeline, click line numbers to set breakpoints, hit **Play**, step line-by-line, inspect variables, and even edit the code to test a fix.
5. **IntelliJ Plugin (Optional Local Cockpit):** Lets you click **"Debug in IntelliJ"** to run that exact same replay locally on your laptop.

```mermaid
flowchart TB
    subgraph CustomerProd["1. Customer Production Environment"]
        App["Spring Boot / Kotlin App\n(@CrashPlay methods)"]
        Agent["crashplay-agent.jar\n(ByteBuddy + RAM RingBuffer + PII Redactor)"]
        App <-->|"Intercepts methods & DB/HTTP"| Agent
    end

    subgraph CrashPlayBackend["2. CrashPlay Control Plane (VPC / Cloud)"]
        API["crashplay-server\n(Kotlin + Spring Boot 3)"]
        PG[("PostgreSQL 16\n(Issues, Projects, Git, Metadata)")]
        S3[("MinIO / S3\n(Zstd Crash Snapshots)")]
        Redis[("Redis\n(Replay Sessions & Queues)")]
        Git["Customer Git Repo + Artifact Registry\n(Fetch exact gitCommitSha code/JARs)"]

        API --> PG
        API --> S3
        API --> Redis
        API <--> Git
    end

    subgraph ReplayCluster["3. CrashPlay Replay Sandbox (Isolated Docker)"]
        Sandbox["Ephemeral Sandbox JVM\n(-agentlib:jdwp + Objenesis + Stubs)"]
        Bridge["JDI / JDWP Debug Bridge\n(Breakpoints, Step, Watch Vars)"]
        Bridge <-->|"JDWP TCP Socket"| Sandbox
    end

    subgraph Developer["4. Developer Browser / IDE"]
        WebIDE["CrashPlay Web Portal\n(Next.js + Monaco Editor)"]
        IntelliJ["IntelliJ IDEA Plugin\n(Optional Local Replay)"]
    end

    Agent -->|"POST /v1/ingest (Zstd, Async)"| API
    WebIDE <-->|"REST + WebSocket"| API
    API <-->|"Start Session / Forward Debug Events"| Bridge
    S3 -->|"Download Snapshot"| Sandbox
    S3 -->|"Download Snapshot"| IntelliJ
```

---

## 2. Deep Dive: Layer 1 — Production Agent (`crashplay-agent.jar`)

### How It Attaches
The customer starts their JVM app with one extra flag (or Spring Boot starter):
```bash
java -javaagent:/opt/crashplay/crashplay-agent.jar \
     -Dcrashplay.service=checkout-api \
     -Dcrashplay.commit=a1b2c3d4e5f6 \
     -jar app.jar
```

### Inside the Agent (4 Sub-Modules)

#### A. Classloader Isolation (Zero Dependency Conflicts)
- If the customer app uses Jackson 2.15 and ByteBuddy 1.14, and CrashPlay uses different versions, they must **never clash**.
- All CrashPlay internal libraries are **shaded/relocated** (e.g., `io.crashplay.shaded.bytebuddy.*`) inside `crashplay-agent.jar`. Only the thin public annotation `@CrashPlay` lives in a tiny dependency JAR (`crashplay-annotations.jar`, <10 KB).

#### B. Bytecode Interceptors (ByteBuddy)
When the JVM loads classes at startup, ByteBuddy checks:
1. **Does this class or method have `@CrashPlay` (or match a remote config rule)?**
   - *Yes:* Inject `OnMethodEnter` and `OnMethodExit` bytecode hooks directly into that method. Because it modifies bytecode directly, **even private methods and internal `this.generateOrderInvoice()` calls are intercepted!**
   - *No:* Leave bytecode **100% untouched** (zero overhead).
2. **Is this a Dependency / I/O Boundary?**
   - **Database:** Spring Data `JpaRepository` / `CrudRepository` methods, JDBC `PreparedStatement.executeQuery()` (or `datasource-proxy`).
   - **HTTP Clients:** `RestTemplate`, `WebClient`, `Feign`, `OkHttp`.
   - **Non-Deterministic Utilities:** `Clock.instant()`, `Instant.now()`, `UUID.randomUUID()` (only intercepted when inside an active `@CrashPlay` recording scope!).

#### C. The In-Memory Flight Recorder (`RecordingContext`)
Think of this as a per-request notebook stored in `ThreadLocal` (and bridged across Kotlin Coroutines via `ThreadContextElement`):

```
Request enters @CrashPlay method:
  [1] Create/borrow RecordingBuffer (max 1 MB / max 250 events)
  [2] Save `thisBefore` (object fields) + `args` (method parameters)
  [3] Inside method: every Repo/HTTP/Clock call checks `RecordingContext.isActive()`:
        - Yes -> append CallRecord(seq=1, target="DiscountRepository.findActiveDiscounts", args=[...], result=[...])
        - No  -> do nothing (normal app behavior, 0 bytes allocated)
  [4] Method exits normally:
        - Clear buffer immediately! Nothing goes to network or DB.
  [5] Method throws Exception:
        - Freeze buffer, attach stack trace + crash line + current `thisAfter`
        - Hand off to Background Uploader Thread (`ArrayBlockingQueue`, size 500)
        - Re-throw exception normally so app error handling (HTTP 500, retry, etc.) works identically!
```

**Fail-Open Guarantee:** If the `ArrayBlockingQueue` is full (e.g., during a massive outage storm) or the CrashPlay Server is unreachable, the agent **drops the debug snapshot and logs a single rate-limited warning**. It **never** blocks, slows down, or crashes the customer's production threads.

#### D. Proxy-Safe & PII-Safe Serializer
Before leaving the production JVM:
1. **Hibernate Lazy Check:** Uses reflection (`Hibernate.isInitialized(obj)`). Uninitialized lazy proxies become `{"__lazy": true, "class": "Order", "id": 101}`—**never firing extra SQL queries**.
2. **Cycle Guard:** Uses `IdentityHashMap` so `Order -> OrderItem -> Order` becomes `{"$ref": "obj_1"}` instead of a `StackOverflowError`.
3. **Depth & Size Caps:** Max depth `5`, max list items `100`, max string length `4096` chars.
4. **PII Redaction:** Masks fields annotated `@Sensitive`/`@Pii`, matching key names (`password`, `token`, `ssn`, `cvv`, `creditCard`, `secret`, `accountNo`), or matching regexes (credit cards, JWTs, SSNs). Supports `HASH_TOKEN` mode (`"MASKED_SHA_a91f"`) so equality checks (`a == b`) still behave identically during replay!

---

## 3. Deep Dive: Layer 2 — Control Plane & Ingestion (`crashplay-server`)

Built with **Kotlin + Spring Boot 3 (Java 21)**.

### Ingestion Pipeline
1. Agent sends `POST /api/v1/ingest` with Zstd-compressed snapshot JSON + API Key header (`X-CrashPlay-Key`).
2. Collector validates auth, computes a **Grouping Fingerprint**:
   - `sha256(service + exceptionClass + crashClass + crashMethod + crashLine)`
3. Upserts `crash_issues` row in **PostgreSQL** (`occurrence_count++`, `last_seen_at = now()`).
4. Uploads raw `.json.zst` payload to **MinIO / S3** (`s3://crashplay-snapshots/{projectId}/{snapshotId}.json.zst`).
5. Inserts searchable metadata row into `crash_snapshots` in **PostgreSQL** (`snapshot_id`, `issue_id`, `git_commit_sha`, `s3_key`, `tags_jsonb`).

### Git & Artifact Connector
- **Source Code Sync:** Connects to GitHub / GitLab / Bitbucket via App/PAT. Caches files by `(repoId, gitCommitSha, filePath)` in Redis/local disk so opening Line 445 in the Web IDE loads in <50 ms and **always matches production line numbers**.
- **Compiled Artifact Sync (For Replay Execution):**
  - CI pipeline uploads either the app Docker image tag (`myapp:a1b2c3d4`) or slim app-classes JAR + dependency manifest to the customer's registry—**OR** CrashPlay Sandbox runs a cached `git checkout a1b2c3d4 && ./gradlew compileKotlin` inside a persistent build cache volume.

---

## 4. Deep Dive: Layer 3 — Replay Sandbox & JDWP Debug Bridge

This is the heart of **CrashPlay**—how clicking **"Play"** in the browser actually executes production Java/Kotlin code safely with breakpoints!

```mermaid
sequenceDiagram
    actor Dev as Developer (Browser)
    participant Web as CrashPlay Web IDE
    participant Srv as crashplay-server
    participant Bridge as JDI Debug Bridge
    participant Sandbox as Sandbox JVM (JDWP + Stubs)

    Dev->>Web: Opens Crash #42 (commit a1b2c3d4)
    Web->>Srv: GET /snapshots/snap_01/source -> returns exact file at a1b2c3d4
    Dev->>Web: Clicks line 120 & 175 (sets breakpoints), clicks "Play"
    Web->>Srv: WS: START_REPLAY(snapshotId, breakpoints=[120, 175])
    Srv->>Sandbox: Boot/Claim worker container for commit a1b2c3d4
    Sandbox->>Sandbox: Start ReplayMain with -agentlib:jdwp (suspend=y)
    Bridge->>Sandbox: Attach JDI VirtualMachine, set BreakpointRequests(120, 175)
    Bridge->>Sandbox: vm.resume()
    Sandbox->>Sandbox: Objenesis creates Service, hydrates `thisBefore` + Stubs
    Sandbox->>Sandbox: Invokes generateOrderInvoice(order)
    Sandbox-->>Bridge: BreakpointEvent hit at Line 120!
    Bridge->>Web: WS: PAUSED(line=120, locals={...}, this={lookupIds:[], billingProfileIds:[901,902]})
    Dev->>Web: Clicks "Step Over"
    Web->>Bridge: WS: STEP_OVER
    Bridge-->>Web: WS: PAUSED(line=121, this={lookupIds:[101]})
    Dev->>Web: Sees bug! Edits line 120 -> this.billingProfileIds, clicks "Re-Run"
    Bridge->>Sandbox: Recompile single file -> Hot-swap / Fresh ClassLoader re-run!
    Sandbox-->>Bridge: Stub Miss Diff OR Success!
    Bridge->>Web: WS: REPLAY_RESULT(status="SUCCESS" or "STUB_MISS_DIFF")
```

### How `ReplayMain` Hydrates and Runs Any Method Without Spring Boot
Inside the Sandbox JVM:
1. Loads `snapshot.json.zst` from S3/MinIO.
2. Uses **Objenesis** (`ObjenesisStd().newInstance(targetClass)`) to allocate `OrderBillingService` **without running constructors** (avoiding Spring/DB initialization).
3. Iterates over fields of `targetClass`:
   - Data fields (`lookupIds`, `billingProfileIds`) → populated from `snapshot.thisBefore`.
   - Dependency fields (`discountRepository`, `restTemplate`, `taxService`) → injected with a **ByteBuddy Dynamic Proxy** (`CrashPlayStubInvocationHandler`).
4. **How `CrashPlayStubInvocationHandler` works:**
   - Every time the method calls `discountRepository.findActiveDiscounts(ids, tierId)`:
     - Looks up the next matching call in `snapshot.dependencyCalls`.
     - **Exact match:** Returns the deserialized production `returnValue` (e.g., `[]`)!
     - **Stub Miss (after user edited code!):** Records a `StubMissEvent(expectedArgs, actualArgs)` and either pauses with a **Diff Alert**, returns user-edited mock data from the UI, or (if enabled) proxies a **read-only `SELECT`** to a staging/replica DB!
5. **Egress & Safety Guardrail (Defense in Depth):**
   - Sandbox container runs with Docker `--network=internal-only` (no internet, no prod DB access).
   - Plus a Sandbox Security Agent blocks `Socket.connect()` and any non-SELECT SQL statement.

### How "Edit Code & Re-Run" Works in 1–2 Seconds
1. User edits Line 120 in Monaco Editor (`this.lookupIds = ...` → `this.billingProfileIds = ...`).
2. `crashplay-server` writes the modified `.kt`/`.java` file into the cached `a1b2c3d4` workspace and runs **incremental single-file compilation** against the already-cached classpath (`kotlinc` / `javac` takes ~1–2s, no full Gradle daemon startup needed if using a warm compiler worker!).
3. Starts a fresh `ReplayMain` child `URLClassLoader` (or JDWP `redefineClasses`) loading the newly compiled `.class` bytes and re-runs the method immediately!

---

## 5. Deep Dive: Layer 4 — Web Portal & Monaco IDE (`crashplay-web`)

Built with **Next.js + TypeScript + Tailwind + Monaco Editor**.

### Core Screens
1. **Crash Feed (Like Sentry, Supercharged):**
   - Groups errors by `service`, `method`, `line`, `gitCommitSha`, occurrence count, and **"Replay Ready ✅"** badge.
2. **Flight Timeline View (Instant Understanding Before Even Hitting Play):**
   - Visualizes the sequence of events before Line 175 crashed:
     - `Method Enter`: `order = { id: 42, ... }`, `thisBefore.billingProfileIds = [901, 902]`
     - `DB Call #1`: `DiscountRepository.findActiveDiscounts([101], 5)` → returned `[]` (0 rows, 12ms)
     - `Crash`: `NullPointerException` at Line 175 (`primaryDiscount == null`)
3. **Interactive Replay IDE:**
   - **Left:** File tree / Call stack frames (`processPendingInvoices` → `generateOrderInvoice`).
   - **Center:** Monaco Editor pinned to `gitCommitSha` with clickable gutter breakpoints + inline variable badges + editable code mode.
   - **Right:** Debugger Panel (`Play`, `Pause`, `Step Over`, `Step Into`, `Restart`), **Variables & Watch**, **Stubbed DB/API Responses Editor** (so user can tweak mock return rows and re-run!).

---

## 6. Deep Dive: Layer 5 — Local IntelliJ Plugin (Developer Favorite)

For developers who prefer debugging inside IntelliJ IDEA instead of a browser:
1. CrashPlay plugin connects to `crashplay-server` using an API token.
2. Displays an inline gutter icon next to Line 175: *"🔥 14 prod crashes on this line — [Debug with Prod Data]"*.
3. Clicking **Debug**:
   - Checks if local Git matches `gitCommitSha` (warns if different, offers temp worktree or best-effort mapping).
   - Downloads `snap_01.json.zst` to `.crashplay/snapshots/`.
   - Launches a lightweight **CrashPlay JUnit/Main Run Configuration** with IntelliJ's native debugger attached and breakpoints ready!
