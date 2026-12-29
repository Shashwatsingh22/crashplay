# 06 — CrashPlay Tech Stack Decisions & Trade-Offs

This document evaluates and finalizes the technologies for **CrashPlay** (**Backend**, **Frontend**, **Database**, **Agent**, and **Naming**), balancing **production safety**, **instrumentation depth**, and **development speed**.

---

## 0. Finalized Core Stack (Quick Reference for Product Build)

| Component | Recommended Stack | Why It Wins for CrashPlay |
| :--- | :--- | :--- |
| **Product Backend (Control Plane + Replay Bridge)** | **Kotlin + Spring Boot 3 (Java 21 Virtual Threads)** (or **Ktor**) | Shares exact JVM tooling (`JDI/JDWP`, `ByteBuddy`, `Objenesis`, `kotlinc`/`javac`) needed to debug & hot-swap JVM code; fast WebSocket streaming for Web IDE breakpoints. |
| **Product Frontend (Dashboard + Web IDE)** | **Next.js (App Router) + React + TypeScript + Tailwind CSS + shadcn/ui + Monaco Editor** | Monaco Editor (VS Code core) gives native Kotlin/Java syntax highlighting, clickable gutter breakpoints, inline variable overlays, and code diffs out of the box. |
| **Primary Database** | **PostgreSQL 16+** | Stores orgs, Git repo connections, `gitCommitSha` metadata, grouped exception issues, and searchable JSONB tags (`service`, `methodName`, `clientId`) with zero ops complexity. |
| **Snapshot Payload Store** | **MinIO / AWS S3 (Zstd-compressed JSON/Smile blobs)** | Keeps heavy 50 KB–2 MB flight-recording payloads out of Postgres so relational queries stay fast and storage stays cheap. |
| **Queue / Session State** | **Redis** (or Postgres `SKIP LOCKED` in MVP) | Tracks active Web IDE debug sessions, rate limits, and async ingestion buffering; upgradeable to Kafka/Redpanda at scale. |
| **Analytics DB (Phase 3+ Scale)** | **ClickHouse** | Optional later addition when ingesting millions of crash timelines/day requiring sub-second analytical queries. |

### Finalized Product Name: **CrashPlay**
- **Chosen Name:** **CrashPlay** (*"Crash happens → press Play"*)
- **Core Annotation:** `@CrashPlay` (or `@CrashPlayRecord`)
- **Runner-up alternatives evaluated:** *StackReplay*, *RewindBox*, *FlightRun*, *MethodReplay*.

---

## 1. Summary of Recommended Tech Stack

| Layer | Recommended Choice | Runner-Up / Alternative | Why Recommended |
| :--- | :--- | :--- | :--- |
| **Prod Agent (Instrumentation)** | **Java Agent + ByteBuddy** | AspectJ / Spring AOP / Raw ASM | Catches private & internal `this.` calls (unlike Spring AOP), much safer/cleaner API than raw ASM, supports runtime `retransformClasses`. |
| **DB / HTTP Boundary Capture** | **ByteBuddy + `datasource-proxy` / OkHttp / WebClient hooks** | eBPF (Cilium/Pixie) | Keeps DB query + Java return objects paired with exact method call frames and Kotlin types; works inside any container/JVM without kernel privileges. |
| **In-Agent Serialization** | **Custom Reflection Walker + Jackson (or Apache Fory)** | Standard Jackson / Kryo | Needs custom Hibernate-lazy-proxy guard, cycle detection (`IdentityHashMap`), depth caps, and inline PII masking before serialization. |
| **Compression & Wire Format** | **JSON/Smile + Zstd** (or Protobuf for envelope) | Raw JSON / Gzip | Zstd compresses repetitive object snapshots 5x–10x faster than Gzip; JSON/Smile keeps snapshots human- & AI-inspectable. |
| **Collector & Control Plane** | **Kotlin (Spring Boot or Ktor)** or **Go** | Node.js / Rust | Kotlin shares JVM serialization models/tooling directly with the target ecosystem; Go is great if prioritizing ultra-low Collector footprint. |
| **Metadata & Search DB** | **PostgreSQL** (MVP) → **ClickHouse** (high volume) | MongoDB / Elasticsearch | Postgres handles crash grouping, auth, rules, and JSONB indexing cleanly at MVP scale with minimal ops overhead. |
| **Snapshot Blob Storage** | **S3 / MinIO (Zstd blobs)** | Postgres `bytea` | Execution timelines can be 50 KB–2 MB each; keeping heavy blobs in S3/MinIO keeps Postgres fast and cheap. |
| **Local Replay Harness** | **JUnit 5 + Objenesis + ByteBuddy Stubs** | Full Spring Boot Test Context | Boots in **<1 second** (vs. 15–40s for full Spring Boot context) because only the target service + stubbed dependencies are instantiated. |
| **IDE Integration** | **IntelliJ IDEA Platform Plugin (Kotlin)** | VS Code Extension | Kotlin/Java Spring Boot developers overwhelmingly use IntelliJ IDEA; native JUnit/Debug API integration is first-class. |
| **Cloud Replay Sandbox** | **Ephemeral Docker / Firecracker microVM + Security Agent** | Shared Worker JVM | Strong tenant/memory isolation + OS-level egress block so replayed code cannot leak or mutate production systems. |
| **Web Dashboard** | **Next.js (React + TypeScript) + Monaco Editor** | Vite SPA | Monaco gives IDE-grade source viewing, inline variable overlays, and live code-diff editing in the browser. |

---

## 2. Key Architecture Decision Records (ADRs)

### ADR-01: ByteBuddy Java Agent vs. Spring AOP
- **Context:** Service methods routinely call helper methods within the same class (e.g., `processPendingInvoices()` → `generateOrderInvoice()`).
- **Decision:** Use **ByteBuddy (`java.lang.instrument`)**.
- **Trade-off:** Slightly steeper learning curve (classloader isolation, avoiding instrumenting JDK internals) than Spring AOP, **but** Spring AOP silently misses self-invocations, `private` methods, `static` helpers, and non-Spring POJOs—making it unusable for reliable method replay.

### ADR-02: In-JVM Boundary Capture vs. eBPF Network Capture
- **Context:** Tools like Keploy use eBPF at the Linux socket layer to record DB wire packets.
- **Decision:** Capture **inside the JVM** at the Repository/JDBC/HTTP client boundary.
- **Trade-off:** Language-specific agent required (JVM first), **but** eBPF cannot see `this` object fields, local variables, Kotlin `data class` structure, or which exact internal method call triggered which SQL query when multiple coroutines/threads share a connection pool.

### ADR-03: Objenesis + Stubbed Service Replay vs. Booting Full Spring Context
- **Context:** A large enterprise monolith (with 20+ Gradle/Maven modules) can take 20–60 seconds to start Spring Boot.
- **Decision:** Reconstruct the target service class directly via **Objenesis** (bypassing constructors) and inject recorded `this` fields + ByteBuddy proxy stubs for its dependencies (`@Autowired` repos/services).
- **Trade-off:** Only works cleanly when dependencies are injected fields/constructor params rather than hidden static global singletons (static singletons like `Clock` / `Env` must also be stubbed by the Replay Agent). Benefit: **<1s replay startup time**.

### ADR-04: Self-Hostable VPC Deployment First (Before Multi-Tenant SaaS)
- **Context:** Production snapshots contain business payloads and potentially sensitive customer state, even after PII redaction.
- **Decision:** Package the Collector + Postgres + MinIO + Web UI as a **Docker Compose / Helm chart** that runs inside the customer's own AWS VPC.
- **Trade-off:** Slightly more setup friction than a pure SaaS endpoint, **but** drastically lowers security/compliance blockers for fintech, banking, and enterprise teams.

---

## 3. Recommended Language Expansion Path (Post-JVM)

Once the JVM (Kotlin/Java) product is proven:
1. **Node.js / TypeScript** (Second target): Use `AsyncLocalStorage` + V8 Inspector / Babel/SWC AST instrumentation. Very fast to port Replay Engine concepts.
2. **Python** (Third target): Leverage Python 3.12+ `sys.monitoring` low-overhead hooks for FastAPI/Django services.
