# 10 — CrashPlay Coding Guidelines & Engineering Standards

> **Purpose:** Standardize all CrashPlay backend, agent, and frontend code around the exact engineering conventions used in our reference Kotlin/Spring Boot codebase—so every developer and AI coding agent writes consistent, review-ready code from day one.

---

## 1. Core Versions & Build Baseline (Backend & Agent)

| Tool / Runtime | Standard Version / Flag |
| :--- | :--- |
| **Language** | **Kotlin `2.1.10`** |
| **JVM Target** | **Java `21`** (`JvmTarget.JVM_21`, `JavaVersion.VERSION_21`) |
| **Backend Framework** | **Spring Boot `3.4.2`** (`spring-boot-starter-parent`) |
| **Kotlin Plugins** | `kotlin-maven-plugin` (`spring`, `all-open` compiler plugins) |
| **Compiler Flags** | `-Xjsr305=strict` (strict nullability enforcement across Java/Kotlin boundaries) |
| **Build Tool** | **Maven ONLY** (`pom.xml`, multi-module — no Gradle) |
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

## 2.5 Documentation, Author & Method Comments (Mandatory)

- **File / Class Author Header:** Every Kotlin/Java class or file **must** include a KDoc/Javadoc header with `@author <Name>` (e.g., `@author Shashwat Singh`).
- **SQL Migration Author Header:** Every Flyway `.sql` file **must** start with `-- @author <Name>` and a brief description comment.
- **Method Documentation:** Every method (public, internal, or private helper) **must** include a concise KDoc/Javadoc comment explaining **what the method does**, its parameters (`@param`), and its return value (`@return`) where applicable.

```kotlin
/**
 * Service responsible for ingesting crash snapshots and indexing metadata.
 *
 * @author Shashwat Singh
 */
@Service
class SnapshotIngestService(...) {
  private val log = LoggerFactory.getLogger(this::class.java)

  /**
   * Validates and stores a compressed crash snapshot in object storage and PostgreSQL.
   *
   * @param payload compressed snapshot bytes
   * @return generated snapshot identifier
   */
  fun ingestSnapshot(payload: ByteArray): String {
    log.info("ingestSnapshot - Processing {} bytes", payload.size)
    ...
  }
}
```

---

## 3. Logging Standards (Mandatory)

- **Logger Declaration (Standard Pattern):**
  ```kotlin
  private val log = LoggerFactory.getLogger(this::class.java)
  ```
- **Method Prefix:** Every log statement (`info`, `debug`, `warn`, `error`) **must start with the enclosing method name followed by ` - `**:

```kotlin
// Correct
log.info("ingestSnapshot - Stored snapshotId={} for service={}", snapshotId, serviceName)
log.warn("flushBuffer - Queue full, dropping snapshot for traceId={}", traceId)
log.error("startReplaySession - Failed to attach JDWP bridge for sessionId={}", sessionId, ex)

// Incorrect (missing methodName prefix)
log.info("Stored snapshot {}", snapshotId)
```

- **All Modules Including Agent:** Always use SLF4J `LoggerFactory` everywhere—including inside `crashplay-agent`. Do **not** create a custom logger class (such as `AgentLogger`). Every log statement must still follow the exact `methodName - message` format.

---

## 4. Database, MyBatis & Migration Standards

- **Primary Database:** **PostgreSQL** (`42.7.5` driver)
- **Data Access:** **MyBatis (`3.0.3`) + Spring JDBC** (avoid Hibernate/JPA in `crashplay-server`; use explicit SQL mappers)
- **Schema Migrations:** **Flyway** (`flyway-database-postgresql`)
  - Location: `src/main/resources/db/migration/`
  - Naming: `V<seq>__<short_snake_case_description>.sql` (e.g., `V1__init_crashplay_schema.sql`)
  - Never modify an already-applied migration file; always create a new versioned migration.
  - **Foreign Key Convention:** Never use inline `REFERENCES`; always add explicit named constraints via `ALTER TABLE`:
    ```sql
    ALTER TABLE crash_issues
      ADD CONSTRAINT crash_issues_project_id_fk
      FOREIGN KEY (project_id) REFERENCES projects(id);
    ```
  - **Lookup / Status Enums:** Store finite statuses/types (issue status, environment, artifact type, build tool, session status, git provider) in `type_group` and `type` tables and reference them via `INT` foreign keys (`status_id`, `environment_id`, etc.) instead of raw strings. Use sequential IDs and register every new group/type in [type-registry.csv](./type-registry.csv) (opens in Excel/Google Sheets with clean Git diffs so multiple developers never collide on IDs).
  - **Uploaded Object Storage Metadata:** Store S3/MinIO bucket, object key, size, compression, and checksum in `storage_objects` and reference it by `storage_object_id` FK from owning tables (`crash_snapshots`).
  - **SQL Documentation:** Add `COMMENT ON TABLE` and `COMMENT ON COLUMN` statements for every table and column.
- **Caching / Session State:** Spring Data Redis (`spring-boot-starter-data-redis`)
- **Object Storage:** AWS SDK v2 (`software.amazon.awssdk:s3-transfer-manager`) compatible with **MinIO** (local/VPC) and **AWS S3** (cloud).

---

## 5. Testing, Coverage & Static Analysis

- **Unit Test Framework:** **JUnit 5** (`useJUnitPlatform()`) + `kotlin-test-junit` + **AssertJ** (`Assertions.assertThat`)
- **Mocking Library:** **Mockito** (`@Mock`, `@InjectMocks`, `MockitoAnnotations.openMocks(this)`) + **Mockito Kotlin** (`org.mockito.kotlin:mockito-kotlin`), and **MockK** (`io.mockk`) where static/object mocking is needed
- **Integration Tests:** `spring-boot-starter-test` with **H2** (`com.h2database:h2`) or Testcontainers PostgreSQL + `flyway-spring-test`
- **Code Coverage:** **JaCoCo** Maven plugin (`0.8.14`) configured across all modules
- **Static Analysis:** **SonarQube** Maven plugin (`sonar-maven-plugin` `3.9.1.2184`)
- **Dependency Hygiene:** Exclude `commons-logging` where applicable (e.g., transitive dependencies)

---

## 6. Clean Code & Repository Structure Rules

1. **Separated Backend / Frontend / Infra Layout:**
   - `backend/` — Multi-module **Maven** workspace (`crashplay-annotations`, `crashplay-agent`, `crashplay-replay-core`, `crashplay-server`, `crashplay-sandbox`, `crashplay-sample-app`)
   - `frontend/` — Standalone Next.js + TypeScript dashboard (`crashplay-web`)
   - `infra/` — Docker Compose & deployment manifests (`postgres`, `minio`, `redis`)
   - `docs/` — Architecture, specs, guidelines, task breakdown
2. **Feature Branch & PR Workflow:** Every task/feature is developed on its own branch (e.g., `feat/1-backend-maven-and-flyway`) and submitted via Pull Request for review before merging into `main`.
3. **Fail-Open in Production Agent:** Any exception inside CrashPlay's agent instrumentation or serializer **must** be caught, rate-limit logged (`methodName - ...`), and swallowed so it **never** alters the host application's control flow or throws CrashPlay errors to end users.
4. **Configuration Discipline:** Resolve all datasource, server, and integration settings via environment variables (`${PG_PRIMARY_HOST}`, `${PG_PORT}`, `${PG_PRIMARY_DB}`, etc.) in `application.yml` without hardcoded fallback credentials; keep local values in `.env` / `.local.env` files (gitignored).
5. **Frontend Alignment (`frontend/`):**
   - **Next.js (App Router) + React + TypeScript (`strict: true`)**
   - Same **2-space indentation**, `lf`, UTF-8, no unused imports, ESLint + Prettier aligned with `.editorconfig`.
6. **Models Subpackage (One Model Per File):**
   - Inside every module or feature package, place data classes, DTOs, and sealed event/response types inside a dedicated `models/` subpackage with **one model per file** (e.g., `buffer/models/FlightEvent.kt`, `buffer/models/MethodEnterEvent.kt`, `buffer/models/DependencyCallEvent.kt`).
   - Do **not** bundle multiple unrelated data classes/models into a single `*Models.kt` or `*Events.kt` file.
7. **Sequential Reviewable PRs & Reading Guide:**
   - Structure each PR's commits in a clear, logical, compile-safe order so reviewers can walk commit-by-commit (e.g., **1. Dependencies/Config → 2. Models/DTOs → 3. Support/Logger → 4. Core Engine → 5. Entry Point / Context → 6. Bridges → 7. Tests**).
   - Every PR description **must** include a numbered **"How to Review This PR (Step-by-Step)"** reading guide ordered top-down by execution flow (like reviewing an API: Controller → ControllerService → ParserService → Tests).
8. **Beginner-Friendly, Easy-to-Read Code (Mandatory):**
   - Write code that **any beginner-level developer** can understand on the first read without needing deep Java/library expertise.
   - Use plain-English variable and method names (e.g., `methodsToWatch`, `wholeClassAnnotated`, `repositoryClasses`).
   - Avoid long chained builder walls or deeply nested generic lambdas—break them into short, step-by-step statements with brief comments explaining *why*.
   - Prefer simple `for` loops and small, single-purpose helper methods over clever one-liners.
   - Keep the entry-point/invocation flow explicit and easy to trace top-to-bottom.
