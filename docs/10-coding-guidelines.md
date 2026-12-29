# 10 — CrashPlay Coding Guidelines & Engineering Standards

> **Purpose:** Standardize all CrashPlay backend, agent, and frontend code around the exact engineering conventions used in our reference Kotlin/Spring Boot codebase—so every developer and AI coding agent writes consistent, review-ready code from day one.

---

## 1. Core Versions & Build Baseline (Backend & Agent)

| Tool / Runtime | Standard Version / Flag |
| :--- | :--- |
| **Language** | **Kotlin `2.1.10`** |
| **JVM Target** | **Java `21`** (`JvmTarget.JVM_21`, `JavaVersion.VERSION_21`) |
| **Backend Framework** | **Spring Boot `3.4.2`** (`io.spring.dependency-management` `1.1.7`) |
| **Kotlin Plugins** | `kotlin("jvm")`, `kotlin("plugin.spring")`, `kotlin("plugin.allopen")` |
| **Compiler Flags** | `-Xjsr305=strict` (strict nullability enforcement across Java/Kotlin boundaries) |
| **Build Tool** | **Gradle (Kotlin DSL)** (`build.gradle.kts`, multi-module) |
| **API Docs** | **SpringDoc OpenAPI (`2.8.4`)** + `spring-boot-starter-validation` |

---

## 2. Formatting & Code Style (Enforced via `.editorconfig`)

All files across the repository (Kotlin, Java, TypeScript, YAML, SQL, JSON, Markdown) **must** follow:
- **Indentation:** **2 spaces** (`indent_style = space`, `indent_size = 2`)
- **No Tabs:** Never use tab characters
- **Line Endings:** `lf` (`\n`)
- **Charset:** `utf-8`
- **Whitespace:** Trim trailing whitespace; always end files with a final newline (`insert_final_newline = true`)
- **Imports (Kotlin):** **No wildcard (`*`) imports** (`ij_kotlin_name_count_to_use_star_import = 999`, `ij_kotlin_name_count_to_use_star_import_for_members = 999`)

---

## 3. Logging Standards (Mandatory)

Every log statement (`info`, `debug`, `warn`, `error`) **must start with the enclosing method name followed by ` - `**:

```kotlin
// Correct
log.info("ingestSnapshot - Stored snapshotId={} for service={}", snapshotId, serviceName)
log.warn("flushBuffer - Queue full, dropping snapshot for traceId={}", traceId)
log.error("startReplaySession - Failed to attach JDWP bridge for sessionId={}", sessionId, ex)

// Incorrect (missing methodName prefix)
log.info("Stored snapshot {}", snapshotId)
```

- **Agent Note:** Inside `crashplay-agent.jar`, use a shaded/lightweight internal logger (to avoid colliding with the customer app's SLF4J/Logback bindings), still following the exact `methodName - message` format.

---

## 4. Database & Migration Standards

- **Primary Database:** **PostgreSQL** (`42.7.5` driver)
- **Schema Migrations:** **Flyway** (`flyway-database-postgresql`)
  - Location: `src/main/resources/db/migration/`
  - Naming: `V<seq>__<short_snake_case_description>.sql` (e.g., `V1__init_crashplay_schema.sql`)
  - Never modify an already-applied migration file; always create a new versioned migration.
- **Caching / Session State:** Spring Data Redis (`spring-boot-starter-data-redis`)
- **Object Storage:** AWS SDK v2 (`software.amazon.awssdk:s3-transfer-manager`) compatible with **MinIO** (local/VPC) and **AWS S3** (cloud).

---

## 5. Testing, Coverage & Static Analysis

- **Unit Test Framework:** **JUnit 5** (`useJUnitPlatform()`) + `kotlin-test-junit`
- **Mocking Library:** **Mockito Kotlin** (`org.mockito.kotlin:mockito-kotlin`)
- **Integration Tests:** `spring-boot-starter-test` with **H2** (`com.h2database:h2`) or Testcontainers PostgreSQL + `flyway-spring-test`
- **Code Coverage:** **JaCoCo** plugin configured on all Gradle modules
- **Static Analysis:** **SonarQube** (`org.sonarqube`)

---

## 6. Clean Code & Module Design Rules

1. **Multi-Module Clean Boundaries:** Keep `crashplay-annotations` (<10 KB, zero transitive deps), `crashplay-agent` (shaded ByteBuddy + serializer), `crashplay-server` (Spring Boot control plane), `crashplay-sandbox` (JDWP/Objenesis runner), and `crashplay-web` (Next.js) cleanly separated.
2. **Fail-Open in Production Agent:** Any exception inside CrashPlay's agent instrumentation or serializer **must** be caught, rate-limit logged (`methodName - ...`), and swallowed so it **never** alters the host application's control flow or throws CrashPlay errors to end users.
3. **Configuration Discipline:** Keep environment-specific secrets/URLs in `.env` / `.local.env` files (gitignored); never hardcode credentials in `application.yml` or source files.
4. **Frontend Alignment (`crashplay-web`):**
   - **Next.js (App Router) + React + TypeScript (`strict: true`)**
   - Same **2-space indentation**, `lf`, UTF-8, no unused imports, ESLint + Prettier aligned with `.editorconfig`.
