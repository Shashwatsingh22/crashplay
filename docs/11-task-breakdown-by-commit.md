# 11 — CrashPlay Task Breakdown (Commit-by-Commit Plan)

> **Purpose:** Break the entire CrashPlay build into small, atomic, verifiable Git commits so development proceeds step-by-step without giant unreviewable PRs.  
> **Conventions:** All commits follow [10-coding-guidelines.md](./10-coding-guidelines.md) (Maven ONLY, Kotlin 2.1.10, Java 21, Spring Boot 3.4.2, 2-space indent, `@author` + method KDocs in every file, `methodName - message` logging, Flyway migrations, JUnit 5 + `mockito-kotlin`).

---

## Phase 0 — Foundation, Flyway Schema & Core Engine PoC (Commits 1–7)
**Milestone Goal:** Establish the Maven multi-module workspace + Flyway DB schema first, then capture a crash from an `@CrashPlay`-annotated service method (including internal `this.` calls + JPA repository responses) into a `snapshot.json` file, and replay that exact method offline in JUnit with **zero database running**.

| # | Commit Message | Scope & Deliverables | Done / Verification Criteria |
| :---: | :--- | :--- | :--- |
| **1** | `chore: scaffold Maven workspace and Flyway V1 schema` | Create separated `backend/` (Maven parent `pom.xml` + `crashplay-annotations`, `crashplay-agent`, `crashplay-replay-core`, `crashplay-server`, `crashplay-sample-app`), `frontend/`, `infra/`, plus `crashplay-server` with Flyway enabled and `V1__init_crashplay_schema.sql` (`type_group`, `type`, `users`, `projects`, `crash_issues`, `storage_objects`, `crash_snapshots`, `build_artifacts`, `replay_sessions`). | `mvn clean verify` passes; Flyway migrates V1 cleanly in test. |
| **2** | `feat(annotations): add @CrashPlay annotation` | Define `@CrashPlay(maxBufferBytes)` in `crashplay-annotations` (<10 KB, zero dependencies; `@Sensitive` deferred to post-MVP). | Module compiles to standalone JAR; unit tests verify annotation retention (`RUNTIME`). |
| **3** | `feat(agent): implement ByteBuddy agent entrypoint and @CrashPlay hooks` | Build `crashplay-agent` (`premain` + Shadow JAR relocating ByteBuddy) with `CrashPlayAgent`, `CrashPlayMethodAdvice`, `DependencyCallAdvice`, `MyBatisMapperAdvice`, `RecordingHook` / `RecordingHookRegistry`, and SLF4J `LoggerFactory` (invoke logic first, zero Spring Data / MyBatis compile dependency). | Agent attaches via `Instrumentation` / `-javaagent`; intercepts `@CrashPlay` methods (class, method, private `this.` calls, exceptions), Spring Data `Repository` calls, and MyBatis `MapperProxy.invoke` queries, forwarding to `RecordingHook.active` fail-open. |
| **4** | `feat(agent): implement ThreadLocal FlightRecorderBuffer and ring eviction` | Implement `RecordingContext`, `FlightRecorderBuffer` (bounded event list + byte budget), one-model-per-file `buffer/models/*.kt` (`FlightEvent`, `MethodEnterEvent`, `DependencyCallEvent`, `ExceptionThrownEvent`), and `CoroutineRecordingElement` (`ThreadContextElement`), wired into Task 3's `RecordingHookRegistry`. | Unit tests verify happy-path `clear()`, nested scope depth, capacity eviction, coroutine thread-hop preservation, and end-to-end hook → buffer recording. |
| **5** | `feat(agent): add proxy-safe, cycle-safe, PII-redacting serializer` | Implement `SnapshotSerializer` using `IdentityHashMap` cycle guard, max depth/collection limits, reflection-based `Hibernate.isInitialized` guard, and regex / field-name PII masking (`HASH_TOKEN` + `REDACT`), wired into exception flush path to emit `snapshot.json`. | Unit tests verify circular objects, uninitialized proxy stubs, PII masking without triggering lazy loads, and valid `snapshot.json` output on exception. |
| **6** | `feat(replay-core): implement Objenesis hydrator and ByteBuddy stub dispatcher` | Build `SnapshotLoader`, `ServiceHydrator` (Objenesis + `thisBefore` field injection), `StubInvocationHandler` (sequential `(bean, method, args)` matching + `StubMissDiff` exception/event), and `CrashPlayJUnitRunner`. | Unit tests hydrate a service without Spring and replay a mocked method call deterministically. |
| **7** | `test(sample-app): add OrderBillingService E2E capture and offline replay test` | Create generic `checkout-api` sample (`OrderBillingService` → `processPendingInvoices` → `generateOrderInvoice`, `DiscountRepository.findActiveDiscounts` + H2). Trigger Line 175 NPE via `-javaagent`, capture `snapshot.json`, then replay in JUnit with **H2 shut down** and verify Line 120 fix triggers `StubMissDiff`. | `mvn test` passes end-to-end: crash captured → offline NPE reproduced → fix diff detected. |

---

## Phase 1 — Self-Hosted Collector, DB & Web Timeline UI (Commits 8–15)
**Milestone Goal:** Replace local JSON file dumps with a full self-hosted CrashPlay stack (Agent → `crashplay-server` → PostgreSQL + MinIO/S3 → Next.js Timeline UI).

| # | Commit Message | Scope & Deliverables | Done / Verification Criteria |
| :---: | :--- | :--- | :--- |
| **8** | `chore(infra): add Docker Compose for PostgreSQL 16, MinIO, and Redis` | Add `infra/docker-compose.yml` + `infra/.env.example` for local & VPC self-hosting (Postgres 16, MinIO with auto-created `crashplay-snapshots` bucket, Redis 7). | `docker compose up -d` brings up healthy Postgres, MinIO, and Redis. |
| **9** | `feat(server): add SpringDoc OpenAPI, MyBatis mappers, and health endpoints` | Configure SpringDoc OpenAPI (`2.8.4`), base MyBatis/JDBC mappers for `projects` and `crash_issues`, and `/v1/ping` health endpoint on `crashplay-server`. | Server boots cleanly against Postgres; `/v1/swagger-ui.html` loads. |
| **10** | `feat(server): implement Zstd snapshot ingestion API and S3/MinIO storage` | Implement `POST /api/v1/ingest` (`X-CrashPlay-Key` auth, Zstd decompression, fingerprint grouping in `crash_issues`, blob upload to MinIO/S3, metadata insert in `crash_snapshots`). | Integration test posts `.json.zst` payload and verifies DB rows + S3 object. |
| **11** | `feat(agent): add async Zstd HTTP dispatcher with fail-open backpressure` | Add `ArrayBlockingQueue` (capacity 500) + background daemon sender in `crashplay-agent` to compress snapshots with Zstd and `POST /api/v1/ingest`, dropping gracefully if server is down/full. | Agent test confirms host app request latency <5ms even when collector is offline. |
| **12** | `feat(server): add crash issues, snapshots, and JUnit export REST APIs` | Implement `GET /api/v1/projects/{slug}/issues`, `GET /api/v1/snapshots/{id}`, and `GET /api/v1/snapshots/{id}/junit-export` (generates downloadable JUnit 5 replay test). | MockMvc/integration tests verify pagination, tag filtering, and valid generated test code. |
| **13** | `feat(frontend): scaffold Next.js 15 TypeScript dashboard in frontend/` | Initialize `frontend/` (`crashplay-web`: 2-space formatting, strict TypeScript, TanStack Query, API client, Crash Issues Feed page with **"Replay Ready"** badges). | `npm run build` passes; Crash Feed displays real issues from `crashplay-server`. |
| **14** | `feat(web): build Flight Timeline and variable inspection view` | Build Snapshot Detail page showing `Method Enter` (`thisBefore`, `args`) → ordered `Dependency Calls` (`findActiveDiscounts` inputs & returned rows) → `Crash Stack Trace`, plus "Download JUnit Replay Test" button. | Developer can diagnose the Line 120 → Line 175 bug visually in the browser without opening logs. |
| **15** | `feat(agent,server): add dynamic HTTP/WebClient hooks and remote recording rules` | Add `RestTemplate` / `WebClient` / `OkHttp` interceptors to agent + `GET /api/v1/agent/rules` polling + `Instrumentation.retransformClasses` for toggling methods without prod restart. | Toggling a rule in DB activates capture on an unannotated method within 30s. |

---

## Phase 2 — Commit-ID Pinning, Sandbox JDWP & Web Debug IDE (Commits 16–22)
**Milestone Goal:** Load exact production `gitCommitSha` code in a Monaco Web IDE, set real breakpoints, step through production state in an isolated sandbox, and edit code to verify fixes live.

| # | Commit Message | Scope & Deliverables | Done / Verification Criteria |
| :---: | :--- | :--- | :--- |
| **16** | `feat(server): add Git provider integration and commit-pinned source API` | Connect GitHub/GitLab API (PAT/App), store repo config in `projects`, implement `GET /api/v1/snapshots/{id}/source` fetching exact file tree at `git_commit_sha` with Redis caching. | Opening a crash fetches the exact commit's source lines regardless of newer `main` commits. |
| **17** | `feat(server): add build artifact registry and commit workspace cache` | Implement `POST /api/v1/artifacts` (CI registers `gitCommitSha` fat-JAR / Docker image) + sandbox artifact/classpath resolver. | Sandbox resolves exact compiled classes & classpath for a given `gitCommitSha`. |
| **18** | `feat(sandbox): build isolated Replay Sandbox JVM with egress kill-switch` | Create `crashplay-sandbox` Docker worker: runs `ReplayMain` with `-agentlib:jdwp=transport=dt_socket,server=y,suspend=y`, security agent blocking outbound sockets & SQL writes. | Sandbox boots in <2s, replays `snapshot.json.zst`, and blocks any real socket/write attempt. |
| **19** | `feat(server): implement JDI/JDWP Debug Bridge and WebSocket controller` | Add `JdwpDebugBridge` (`com.sun.jdi`) in `crashplay-server` + `/ws/replay/{sessionId}` handling `START_REPLAY`, `SET_BREAKPOINTS`, `STEP_OVER`, `STEP_INTO`, `RESUME`, `EVALUATE`, streaming `PAUSED` events. | WebSocket test sets breakpoint at Line 120, steps to Line 121, and reads live variables. |
| **20** | `feat(web): embed Monaco Web Debug IDE with gutter breakpoints and variable watch` | Build interactive Web IDE page: Monaco Editor pinned to `gitCommitSha`, clickable gutter breakpoints, Step/Play controls, `this` & `locals` inspector, and Stub Diff Viewer. | Developer can set breakpoints on Line 120 & 175 in browser and step through live execution. |
| **21** | `feat(sandbox,web): add incremental single-file compile and Patch-and-ReRun` | Support `PATCH_AND_RERUN`: edit Line 120 in Monaco → incremental `kotlinc`/`javac` compile against cached commit classpath → child `URLClassLoader` re-run + interactive stub editor for `STUB_MISS_DIFF`. | Editing Line 120 in browser compiles & re-runs in <3s, surfacing `STUB_MISS_DIFF` clearly. |
| **22** | `feat(intellij): build IntelliJ IDEA plugin for 1-click local prod replay` | Create `crashplay-intellij` plugin: gutter crash markers, snapshot download, Git SHA warning check, 1-click JUnit debug launch directly inside IntelliJ. | Clicking gutter icon on Line 175 launches local IntelliJ debugger paused with prod data. |

---

## Phase 3 — Production Hardening & Enterprise Features (Commits 23–26)
**Milestone Goal:** Production-grade safety, multi-instance orchestration, read-only shadow DB fallback, and AI root-cause co-pilot.

| # | Commit Message | Scope & Deliverables | Done / Verification Criteria |
| :---: | :--- | :--- | :--- |
| **23** | `feat(agent): add deep line-level local variable probe via bytecode retransform` | Allow optional on-demand local-variable capture at specific lines in prod (`CaptureLines` rule) using ASM/ByteBuddy local-variable table inspection. | Enabling deep probe on Line 120 captures exact local variable changes before crash. |
| **24** | `feat(sandbox): add optional Read-Only Replica SQL proxy for stub misses` | On `STUB_MISS_DIFF` during a code-fix replay, optionally proxy `SELECT`-only JDBC queries to a configured read-only staging/scrubbed replica (strictly rejecting DML/DDL). | Fix verification succeeds end-to-end with real read-only rows after query args change. |
| **25** | `feat(server): add sandbox worker pool manager and session cleanup` | Warm-pool container manager (`Docker` / Kubernetes Job API) with idle TTL eviction, memory/CPU cgroup caps, and concurrent session limits. | Multiple developers can run isolated Web IDE debug sessions concurrently without OOM. |
| **26** | `feat(server,web): add AI Root-Cause Co-Pilot analyzing flight-recorded snapshots` | Feed redacted `snapshot-v1.json` (`thisBefore`, `args`, `timelineEvents`, `gitCommitSha` source) to LLM endpoint to highlight the probable root-cause line (e.g. Line 120) automatically. | Issue page shows an AI explanation citing exact recorded `findActiveDiscounts` values. |
