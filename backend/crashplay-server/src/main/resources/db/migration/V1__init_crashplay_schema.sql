-- @author Shashwat Singh
-- Initial CrashPlay schema: lookup type tables, users, projects, crash issues, crash snapshots, build artifacts, recording rules, and replay sessions.

CREATE TABLE type_group (
  id         INT PRIMARY KEY,
  name       VARCHAR(120) NOT NULL UNIQUE,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE type_group IS 'Master lookup category groups for CrashPlay statuses, environments, artifact types, and providers.';
COMMENT ON COLUMN type_group.id IS 'Unique numeric identifier for the lookup category group.';
COMMENT ON COLUMN type_group.name IS 'Human-readable name of the lookup group (e.g., Crash Issue Status).';
COMMENT ON COLUMN type_group.created_at IS 'Timestamp when the lookup group was created.';

CREATE TABLE type (
  id         INT PRIMARY KEY,
  group_id   INT NOT NULL,
  name       VARCHAR(120) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_type_group_name UNIQUE (group_id, name)
);

ALTER TABLE type
  ADD CONSTRAINT type_group_id_fk
  FOREIGN KEY (group_id) REFERENCES type_group(id);

COMMENT ON TABLE type IS 'Lookup values belonging to a type_group (replaces hardcoded string enums across tables).';
COMMENT ON COLUMN type.id IS 'Unique numeric identifier referenced by status_id / type_id foreign keys.';
COMMENT ON COLUMN type.group_id IS 'Foreign key to type_group(id) identifying which category this value belongs to.';
COMMENT ON COLUMN type.name IS 'Enum-like display value within the group (e.g., OPEN, PRODUCTION, MAVEN).';
COMMENT ON COLUMN type.created_at IS 'Timestamp when the lookup value was created.';

CREATE TABLE users (
  id         UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  email      VARCHAR(255) NOT NULL UNIQUE,
  full_name  VARCHAR(150) NOT NULL,
  created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE users IS 'CrashPlay portal users who inspect crashes and launch replay debug sessions.';
COMMENT ON COLUMN users.id IS 'Unique UUID identifier for the CrashPlay user.';
COMMENT ON COLUMN users.email IS 'Unique login/SSO email address of the user.';
COMMENT ON COLUMN users.full_name IS 'Display name of the developer.';
COMMENT ON COLUMN users.created_at IS 'Timestamp when the user account was provisioned.';

CREATE TABLE projects (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  name            VARCHAR(120) NOT NULL,
  slug            VARCHAR(120) NOT NULL UNIQUE,
  api_key_hash    VARCHAR(128) NOT NULL,
  git_provider_id INT,
  git_repo_url    TEXT,
  default_branch  VARCHAR(64) NOT NULL DEFAULT 'main',
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE projects
  ADD CONSTRAINT projects_git_provider_id_fk
  FOREIGN KEY (git_provider_id) REFERENCES type(id);

COMMENT ON TABLE projects IS 'Customer applications/services onboarded to CrashPlay.';
COMMENT ON COLUMN projects.id IS 'Unique UUID identifier for the onboarded service project.';
COMMENT ON COLUMN projects.name IS 'Human-readable project or microservice name (e.g., checkout-api).';
COMMENT ON COLUMN projects.slug IS 'URL-safe unique short identifier used in API routes and dashboards (e.g., checkout-api).';
COMMENT ON COLUMN projects.api_key_hash IS 'SHA-256/bcrypt hash of the X-CrashPlay-Key ingestion token used by the Java agent.';
COMMENT ON COLUMN projects.git_provider_id IS 'Optional foreign key to type(id) (group 6: GITHUB, GITLAB, BITBUCKET).';
COMMENT ON COLUMN projects.git_repo_url IS 'Git repository URL used to fetch source files at the exact production git_commit_sha.';
COMMENT ON COLUMN projects.default_branch IS 'Default Git branch name (e.g., main).';
COMMENT ON COLUMN projects.created_at IS 'Timestamp when the project was registered.';

CREATE TABLE crash_issues (
  id               UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id       UUID NOT NULL,
  fingerprint      VARCHAR(64) NOT NULL,
  exception_type   VARCHAR(255) NOT NULL,
  exception_msg    TEXT,
  class_name       VARCHAR(500) NOT NULL,
  method_name      VARCHAR(255) NOT NULL,
  line_number      INT NOT NULL,
  status_id        INT NOT NULL DEFAULT 1,
  occurrence_count BIGINT NOT NULL DEFAULT 1,
  first_seen_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_seen_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_crash_issues_project_fingerprint UNIQUE (project_id, fingerprint)
);

ALTER TABLE crash_issues
  ADD CONSTRAINT crash_issues_project_id_fk
  FOREIGN KEY (project_id) REFERENCES projects(id);

ALTER TABLE crash_issues
  ADD CONSTRAINT crash_issues_status_id_fk
  FOREIGN KEY (status_id) REFERENCES type(id);

COMMENT ON TABLE crash_issues IS 'Deduplicated crash issue groups; multiple occurrences of the same crash roll up into one issue.';
COMMENT ON COLUMN crash_issues.id IS 'Unique UUID identifier for the grouped crash issue.';
COMMENT ON COLUMN crash_issues.project_id IS 'Foreign key to projects(id) owning this crash issue.';
COMMENT ON COLUMN crash_issues.fingerprint IS 'Deterministic SHA-256 hash of (service_name + exception_type + class_name + method_name + line_number) generated on ingestion to deduplicate repeated crashes into one issue.';
COMMENT ON COLUMN crash_issues.exception_type IS 'Fully qualified runtime exception class name (kept as VARCHAR rather than a fixed FK table so any standard or custom customer exception can be ingested dynamically).';
COMMENT ON COLUMN crash_issues.exception_msg IS 'Latest exception message associated with this crash issue.';
COMMENT ON COLUMN crash_issues.class_name IS 'Fully qualified class name where the unhandled exception occurred.';
COMMENT ON COLUMN crash_issues.method_name IS 'Method name where the unhandled exception occurred.';
COMMENT ON COLUMN crash_issues.line_number IS 'Source code line number where the exception was thrown.';
COMMENT ON COLUMN crash_issues.status_id IS 'Foreign key to type(id) (group 1: OPEN, RESOLVED, IGNORED).';
COMMENT ON COLUMN crash_issues.occurrence_count IS 'Total number of captured crash snapshots grouped under this fingerprint.';
COMMENT ON COLUMN crash_issues.first_seen_at IS 'Timestamp of the earliest crash recorded for this issue.';
COMMENT ON COLUMN crash_issues.last_seen_at IS 'Timestamp of the most recent crash recorded for this issue.';

CREATE TABLE storage_objects (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  bucket_name     VARCHAR(255) NOT NULL,
  object_key      TEXT NOT NULL,
  size_bytes      BIGINT NOT NULL,
  content_type    VARCHAR(128) NOT NULL DEFAULT 'application/octet-stream',
  compression     VARCHAR(32),
  checksum_sha256 VARCHAR(64),
  storage_region  VARCHAR(64),
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_storage_objects_bucket_key UNIQUE (bucket_name, object_key)
);

COMMENT ON TABLE storage_objects IS 'Central registry of files/blobs uploaded to S3 or MinIO (bucket, path, size, checksum) so other tables reference files by primary key instead of repeating storage details.';
COMMENT ON COLUMN storage_objects.id IS 'Unique UUID primary key referenced by tables that own an uploaded object (e.g., crash_snapshots.storage_object_id).';
COMMENT ON COLUMN storage_objects.bucket_name IS 'S3 or MinIO bucket name where the object is stored (e.g., crashplay-snapshots).';
COMMENT ON COLUMN storage_objects.object_key IS 'Full path/key inside the bucket (e.g., checkout-api/2026/12/snap-123.json.zst).';
COMMENT ON COLUMN storage_objects.size_bytes IS 'Stored object size in bytes (after compression, if applied).';
COMMENT ON COLUMN storage_objects.content_type IS 'MIME type of the stored object (e.g., application/json, application/zstd).';
COMMENT ON COLUMN storage_objects.compression IS 'Optional compression algorithm applied to the payload (e.g., zstd, gzip, or null if uncompressed).';
COMMENT ON COLUMN storage_objects.checksum_sha256 IS 'Optional SHA-256 checksum of the stored bytes for integrity verification.';
COMMENT ON COLUMN storage_objects.storage_region IS 'Cloud/object-store region where the bucket lives (e.g., ap-south-1, or local for MinIO).';
COMMENT ON COLUMN storage_objects.created_at IS 'Timestamp when the object record was registered.';

CREATE TABLE crash_snapshots (
  id                UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id        UUID NOT NULL,
  issue_id          UUID NOT NULL,
  environment_id    INT NOT NULL,
  service_name      VARCHAR(120) NOT NULL,
  git_commit_sha    VARCHAR(64) NOT NULL,
  trace_id          VARCHAR(64),
  storage_object_id UUID NOT NULL,
  replay_ready      BOOLEAN NOT NULL DEFAULT true,
  tags              JSONB NOT NULL DEFAULT '{}',
  occurred_at       TIMESTAMP WITH TIME ZONE NOT NULL,
  created_at        TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE crash_snapshots
  ADD CONSTRAINT crash_snapshots_project_id_fk
  FOREIGN KEY (project_id) REFERENCES projects(id);

ALTER TABLE crash_snapshots
  ADD CONSTRAINT crash_snapshots_issue_id_fk
  FOREIGN KEY (issue_id) REFERENCES crash_issues(id);

ALTER TABLE crash_snapshots
  ADD CONSTRAINT crash_snapshots_environment_id_fk
  FOREIGN KEY (environment_id) REFERENCES type(id);

ALTER TABLE crash_snapshots
  ADD CONSTRAINT crash_snapshots_storage_object_id_fk
  FOREIGN KEY (storage_object_id) REFERENCES storage_objects(id);

CREATE INDEX idx_snapshots_issue_time ON crash_snapshots (issue_id, occurred_at DESC);
CREATE INDEX idx_snapshots_commit ON crash_snapshots (project_id, git_commit_sha);

COMMENT ON TABLE crash_snapshots IS 'Metadata index for individual exception flight-recording snapshots; the actual file location/size lives in storage_objects (S3/MinIO).';
COMMENT ON COLUMN crash_snapshots.id IS 'Unique UUID identifier for a single captured crash occurrence.';
COMMENT ON COLUMN crash_snapshots.project_id IS 'Foreign key to projects(id) that emitted this snapshot.';
COMMENT ON COLUMN crash_snapshots.issue_id IS 'Foreign key to crash_issues(id) linking this occurrence to its grouped issue.';
COMMENT ON COLUMN crash_snapshots.environment_id IS 'Foreign key to type(id) (group 2: PRODUCTION, STAGING, UAT, DEV).';
COMMENT ON COLUMN crash_snapshots.service_name IS 'Logical service name reported by the CrashPlay Java agent.';
COMMENT ON COLUMN crash_snapshots.git_commit_sha IS 'Exact Git commit SHA running in production when the crash occurred, used to pin source lines and compiled artifacts.';
COMMENT ON COLUMN crash_snapshots.trace_id IS 'Distributed trace/correlation ID (e.g., OpenTelemetry/MDC traceId) linking this crash to logs and APM traces.';
COMMENT ON COLUMN crash_snapshots.storage_object_id IS 'Foreign key to storage_objects(id) pointing to the uploaded Zstd-compressed snapshot file in S3/MinIO.';
COMMENT ON COLUMN crash_snapshots.replay_ready IS 'True when all inputs and dependency stubs are complete enough for deterministic replay; false if buffer overflowed or lazy proxies/artifacts are missing (still kept as error telemetry).';
COMMENT ON COLUMN crash_snapshots.tags IS 'Indexed searchable key-value tags extracted from the request (e.g., customerId, tenantId).';
COMMENT ON COLUMN crash_snapshots.occurred_at IS 'Timestamp when the exception occurred inside the production JVM.';
COMMENT ON COLUMN crash_snapshots.created_at IS 'Timestamp when the snapshot metadata was ingested by crashplay-server.';

CREATE TABLE build_artifacts (
  id               UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id       UUID NOT NULL,
  git_commit_sha   VARCHAR(64) NOT NULL,
  artifact_type_id INT NOT NULL,
  artifact_uri     TEXT NOT NULL,
  build_tool_id    INT,
  created_at       TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_build_artifacts_commit_type UNIQUE (project_id, git_commit_sha, artifact_type_id)
);

ALTER TABLE build_artifacts
  ADD CONSTRAINT build_artifacts_project_id_fk
  FOREIGN KEY (project_id) REFERENCES projects(id);

ALTER TABLE build_artifacts
  ADD CONSTRAINT build_artifacts_artifact_type_id_fk
  FOREIGN KEY (artifact_type_id) REFERENCES type(id);

ALTER TABLE build_artifacts
  ADD CONSTRAINT build_artifacts_build_tool_id_fk
  FOREIGN KEY (build_tool_id) REFERENCES type(id);

COMMENT ON TABLE build_artifacts IS 'Registry mapping each production git_commit_sha to its compiled JAR, Docker image, or Git source so the Replay Sandbox loads exact matching bytecode and models.';
COMMENT ON COLUMN build_artifacts.id IS 'Unique UUID identifier for the registered build artifact.';
COMMENT ON COLUMN build_artifacts.project_id IS 'Foreign key to projects(id) owning this build artifact.';
COMMENT ON COLUMN build_artifacts.git_commit_sha IS 'Git commit SHA produced by CI for this artifact.';
COMMENT ON COLUMN build_artifacts.artifact_type_id IS 'Foreign key to type(id) (group 3: DOCKER_IMAGE, FAT_JAR, GIT_SOURCE).';
COMMENT ON COLUMN build_artifacts.artifact_uri IS 'Registry URI or storage path to the artifact (e.g., s3://..., ecr.../api:sha).';
COMMENT ON COLUMN build_artifacts.build_tool_id IS 'Optional foreign key to type(id) (group 4: MAVEN, GRADLE) indicating how to incrementally recompile edited files in sandbox.';
COMMENT ON COLUMN build_artifacts.created_at IS 'Timestamp when CI registered the artifact.';

CREATE TABLE recording_rules (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id      UUID NOT NULL,
  class_pattern   VARCHAR(500) NOT NULL,
  method_pattern  VARCHAR(255) NOT NULL,
  capture_lines   JSONB NOT NULL DEFAULT '[]',
  enabled         BOOLEAN NOT NULL DEFAULT true,
  expires_at      TIMESTAMP WITH TIME ZONE,
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE recording_rules
  ADD CONSTRAINT recording_rules_project_id_fk
  FOREIGN KEY (project_id) REFERENCES projects(id);

COMMENT ON TABLE recording_rules IS 'Lets you turn CrashPlay recording ON for any method from the dashboard without editing code or redeploying. The agent checks this table every ~30s and starts capturing the listed class/method (and optional line numbers) until disabled or expires_at passes.';
COMMENT ON COLUMN recording_rules.id IS 'Unique UUID identifier for the remote recording rule.';
COMMENT ON COLUMN recording_rules.project_id IS 'Foreign key to projects(id) to which this rule applies.';
COMMENT ON COLUMN recording_rules.class_pattern IS 'Which class to start recording (e.g., com.acme.orders.PaymentService).';
COMMENT ON COLUMN recording_rules.method_pattern IS 'Which method inside that class to record (e.g., applyCoupon).';
COMMENT ON COLUMN recording_rules.capture_lines IS 'Optional extra line numbers (JSON array, e.g., [42, 58]) where variable values should also be captured before a crash.';
COMMENT ON COLUMN recording_rules.enabled IS 'Turns this rule ON (true) or OFF (false).';
COMMENT ON COLUMN recording_rules.expires_at IS 'Optional time when CrashPlay automatically stops watching this method (so temporary debugging turns itself off).';
COMMENT ON COLUMN recording_rules.created_at IS 'Timestamp when the rule was created.';

CREATE TABLE replay_sessions (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  snapshot_id     UUID NOT NULL,
  user_id         UUID NOT NULL,
  sandbox_pod_id  VARCHAR(128),
  status_id       INT NOT NULL DEFAULT 13,
  modified_files  JSONB NOT NULL DEFAULT '{}',
  custom_stubs    JSONB NOT NULL DEFAULT '[]',
  started_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  ended_at        TIMESTAMP WITH TIME ZONE
);

ALTER TABLE replay_sessions
  ADD CONSTRAINT replay_sessions_snapshot_id_fk
  FOREIGN KEY (snapshot_id) REFERENCES crash_snapshots(id);

ALTER TABLE replay_sessions
  ADD CONSTRAINT replay_sessions_user_id_fk
  FOREIGN KEY (user_id) REFERENCES users(id);

ALTER TABLE replay_sessions
  ADD CONSTRAINT replay_sessions_status_id_fk
  FOREIGN KEY (status_id) REFERENCES type(id);

COMMENT ON TABLE replay_sessions IS 'Tracks active and historical Web IDE / Sandbox debug replay sessions launched against captured crash snapshots.';
COMMENT ON COLUMN replay_sessions.id IS 'Unique UUID identifier for the debug replay session (also used in WebSocket /ws/replay/{sessionId}).';
COMMENT ON COLUMN replay_sessions.snapshot_id IS 'Foreign key to crash_snapshots(id) being replayed in this session.';
COMMENT ON COLUMN replay_sessions.user_id IS 'Foreign key to users(id) identifying the developer who started this replay session.';
COMMENT ON COLUMN replay_sessions.sandbox_pod_id IS 'External Docker container ID or Kubernetes Pod name assigned by the container orchestrator for routing JDWP debug commands (runtime identifier, not a DB FK).';
COMMENT ON COLUMN replay_sessions.status_id IS 'Foreign key to type(id) (group 5: STARTING, PAUSED, RUNNING, COMPLETED, FAILED).';
COMMENT ON COLUMN replay_sessions.modified_files IS 'JSON map of file paths to edited source code tested via Patch-and-ReRun during this session.';
COMMENT ON COLUMN replay_sessions.custom_stubs IS 'JSON array of developer-modified mock return values tested during this replay session.';
COMMENT ON COLUMN replay_sessions.started_at IS 'Timestamp when the replay session was initiated.';
COMMENT ON COLUMN replay_sessions.ended_at IS 'Timestamp when the replay session completed or terminated.';

-- Seed type_group lookup categories
INSERT INTO type_group (id, name) VALUES
  (1, 'Crash Issue Status'),
  (2, 'Runtime Environment'),
  (3, 'Build Artifact Type'),
  (4, 'Build Tool'),
  (5, 'Replay Session Status'),
  (6, 'Git Provider');

-- Seed type lookup entries (sequential IDs; tracked in docs/type-registry.csv)
INSERT INTO type (id, group_id, name) VALUES
  (1, 1, 'OPEN'),
  (2, 1, 'RESOLVED'),
  (3, 1, 'IGNORED'),
  (4, 2, 'PRODUCTION'),
  (5, 2, 'STAGING'),
  (6, 2, 'UAT'),
  (7, 2, 'DEV'),
  (8, 3, 'DOCKER_IMAGE'),
  (9, 3, 'FAT_JAR'),
  (10, 3, 'GIT_SOURCE'),
  (11, 4, 'MAVEN'),
  (12, 4, 'GRADLE'),
  (13, 5, 'STARTING'),
  (14, 5, 'PAUSED'),
  (15, 5, 'RUNNING'),
  (16, 5, 'COMPLETED'),
  (17, 5, 'FAILED'),
  (18, 6, 'GITHUB'),
  (19, 6, 'GITLAB'),
  (20, 6, 'BITBUCKET');
