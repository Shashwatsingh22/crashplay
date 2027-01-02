# CrashPlay — Architecture & Product Discovery Docs

> **Product Name:** **CrashPlay** (*"Crash happens → press Play"*)  
> **Status:** Discussion & Architecture Design Phase (No code implementation yet)  
> **Primary Target Runtime (MVP):** JVM (Kotlin & Java, Spring Boot / JPA / Coroutines)  
> **Core Value Proposition:** Turn any production exception into a 1-click, deterministic, locally or sandbox-replayable method execution—complete with method arguments, `this` object state, internal DB/API call responses, and variable history leading up to the crash.

---

## Purpose of This Folder

This directory breaks down the product concept, feasibility, market landscape, technical architecture, tech stack decisions, and implementation roadmap into modular Markdown files so both human engineers and AI coding agents can consume specific sections without context bloat.

## Document Index

| File | Focus | Summary for AI / Readers |
| :--- | :--- | :--- |
| [01-problem-statement.md](./01-problem-statement.md) | **Problem & Vision** | Defines the developer debugging bottleneck using a generic e-commerce `OrderBillingService` NPE example (Line 120 mutation → Line 152 null → Line 175 NPE). |
| [02-feasibility-analysis.md](./02-feasibility-analysis.md) | **Feasibility & Risks** | Evaluates performance overhead, JVM pitfalls (self-invocation, Hibernate lazy loading, JIT/threads), PII/compliance, and safety of "live on-the-fly" re-execution. |
| [03-market-and-competitor-analysis.md](./03-market-and-competitor-analysis.md) | **Market Landscape** | Compares Sentry, Datadog Dynamic Instrumentation, Lightrun, Rookout, Unlogged, Keploy, Replay.io, and Chronon; defines our specific competitive wedge. |
| [04-solution-architecture.md](./04-solution-architecture.md) | **System Design** | Details the Flight-Recorder Ring Buffer, ByteBuddy bytecode instrumentation, dependency stubbing (DB/HTTP), serialization, storage schema, and Replay Engine. |
| [05-how-to-build-and-mvp-roadmap.md](./05-how-to-build-and-mvp-roadmap.md) | **Build Plan & MVP** | Phased engineering plan from a 4-week JVM proof-of-concept to an IntelliJ plugin and isolated cloud sandbox replay runner. |
| [06-tech-stack-decisions.md](./06-tech-stack-decisions.md) | **Tech Stack & ADRs** | Compares candidate technologies (ByteBuddy vs. Spring AOP vs. JVMTI, Fory/Kryo vs. Jackson, Postgres + S3 vs. ClickHouse, Firecracker vs. Docker) with final picks. |
| [07-proposed-design-and-spec.md](./07-proposed-design-and-spec.md) | **Proposed Design Spec** | Captures the agreed opt-in `@CrashPlay` annotation approach, exception-only DB flush, test-style auto-mocking, Git commit-ID pinning, and Monaco Web IDE + JDWP debugger design. |
| [08-detailed-architecture-blueprint.md](./08-detailed-architecture-blueprint.md) | **Deep-Dive Blueprint** | Plain-English + engineering breakdown of all 5 CrashPlay layers (Agent, Collector, Sandbox + JDWP Bridge, Web IDE, IntelliJ Plugin). |
| [09-database-schema-and-api-contracts.md](./09-database-schema-and-api-contracts.md) | **DB Schema & APIs** | Concrete PostgreSQL DDL, S3 snapshot JSON schema, REST ingest/portal APIs, and WebSocket debugger protocol. |
| [10-coding-guidelines.md](./10-coding-guidelines.md) | **Coding Guidelines** | **Start here:** working agreement for every developer and AI agent (task sheet → approval → one PR per feature), plus exact Maven-only, Kotlin 2.1.10 / Java 21 / Spring Boot 3.4.2 standards, 2-space `.editorconfig`, `@author` + method KDocs, `methodName - message` logging, Flyway, JUnit 5 + `mockito-kotlin`, JaCoCo/SonarQube rules. |
| [11-task-breakdown-by-commit.md](./11-task-breakdown-by-commit.md) | **Task Breakdown** | Atomic commit-by-commit build plan (Commits 1–26 across Phases 0–3) with exact deliverables and verification criteria. |
| [task-sheets/](./task-sheets/) | **Task Sheets** | One approved task sheet per piece of work, with live task status (see Section 0 of the coding guidelines). |
| [type-registry.csv](./type-registry.csv) | **Type ID Registry** | Excel-friendly CSV tracking all `type_group` and sequential `type` IDs (`1..20`) to prevent ID collisions across developers. |

---

## 30-Second Mental Model

```
Traditional APM (Sentry):
  Production Crash ──▶ Stack Trace + Shallow Context ──▶ Dev guesses root cause ──▶ Manual prod DB export + local mocking (Hours/Days)

Our Product ("Flight-Recorded Production Replay Debugger"):
  Request Starts ──▶ In-Memory Ring Buffer records method args, `this` state, & internal DB/HTTP I/O
     ├── Happy Path (99.9%) ──▶ Buffer discarded in memory (Zero DB writes, minimal CPU)
     └── Exception Occurs   ──▶ Async flush: Trace + Snapshots + Stubbed I/O saved to Collector DB
                                      │
                                      ▼
                             Developer clicks "Replay" (IDE Plugin or Safe Cloud Sandbox)
                                      │
                                      ▼
                             Method executes deterministically with recorded prod inputs & stubbed DB rows;
                             Dev steps through lines, spots Line 120 bug, edits code, and verifies fix in seconds.
```
