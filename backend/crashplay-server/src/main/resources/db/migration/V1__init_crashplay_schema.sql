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

CREATE TABLE crash_snapshots (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id      UUID NOT NULL,
  issue_id        UUID NOT NULL,
  environment_id  INT NOT NULL,
  service_name    VARCHAR(120) NOT NULL,
  git_commit_sha  VARCHAR(64) NOT NULL,
  trace_id        VARCHAR(64),
  s3_blob_key     TEXT NOT NULL,
  payload_bytes   INT NOT NULL,
  replay_ready    BOOLEAN NOT NULL DEFAULT true,
  tags            JSONB NOT NULL DEFAULT '{}',
  occurred_at     TIMESTAMP WITH TIME ZONE NOT NULL,
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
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

CREATE INDEX idx_snapshots_issue_time ON crash_snapshots (issue_id, occurred_at DESC);
CREATE INDEX idx_snapshots_commit ON crash_snapshots (project_id, git_commit_sha);

COMMENT ON TABLE crash_snapshots IS 'Metadata index for individual exception flight-recording snapshots; heavy serialized state is stored in S3/MinIO.';
COMMENT ON COLUMN crash_snapshots.id IS 'Unique UUID identifier for a single captured crash occurrence.';
COMMENT ON COLUMN crash_snapshots.project_id IS 'Foreign key to projects(id) that emitted this snapshot.';
COMMENT ON COLUMN crash_snapshots.issue_id IS 'Foreign key to crash_issues(id) linking this occurrence to its grouped issue.';
COMMENT ON COLUMN crash_snapshots.environment_id IS 'Foreign key to type(id) (group 2: PRODUCTION, STAGING, UAT, DEV).';
COMMENT ON COLUMN crash_snapshots.service_name IS 'Logical service name reported by the CrashPlay Java agent.';
COMMENT ON COLUMN crash_snapshots.git_commit_sha IS 'Exact Git commit SHA running in production when the crash occurred, used to pin source lines and compiled artifacts.';
COMMENT ON COLUMN crash_snapshots.trace_id IS 'Distributed trace/correlation ID (e.g., OpenTelemetry/MDC traceId) linking this crash to logs and APM traces.';
COMMENT ON COLUMN crash_snapshots.s3_blob_key IS 'Object key in S3/MinIO pointing to the Zstd-compressed flight-recording JSON payload.';
COMMENT ON COLUMN crash_snapshots.payload_bytes IS 'Compressed size in bytes of the stored S3/MinIO snapshot blob.';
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

COMMENT ON TABLE recording_rules IS 'Dynamic remote recording rules polled by the production agent to enable flight recording or line-level local variable probes on unannotated methods without redeploying.';
COMMENT ON COLUMN recording_rules.id IS 'Unique UUID identifier for the remote recording rule.';
COMMENT ON COLUMN recording_rules.project_id IS 'Foreign key to projects(id) to which this rule applies.';
COMMENT ON COLUMN recording_rules.class_pattern IS 'Exact class name or wildcard pattern to instrument dynamically (e.g., com.acme.orders.OrderBillingService).';
COMMENT ON COLUMN recording_rules.method_pattern IS 'Method name or pattern inside the target class to record.';
COMMENT ON COLUMN recording_rules.capture_lines IS 'JSON array of optional line numbers where deep local-variable checkpoints should be injected via bytecode retransformation.';
COMMENT ON COLUMN recording_rules.enabled IS 'Whether the agent should currently activate this rule.';
COMMENT ON COLUMN recording_rules.expires_at IS 'Optional auto-expiration timestamp so temporary production probes automatically turn off.';
COMMENT ON COLUMN recording_rules.created_at IS 'Timestamp when the rule was created.';

CREATE TABLE replay_sessions (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  snapshot_id     UUID NOT NULL,
  user_id         UUID NOT NULL,
  sandbox_pod_id  VARCHAR(128),
  status_id       INT NOT NULL DEFAULT 401,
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

-- Seed type lookup entries
INSERT INTO type (id, group_id, name) VALUES
  (1, 1, 'OPEN'),
  (2, 1, 'RESOLVED'),
  (3, 1, 'IGNORED'),
  (101, 2, 'PRODUCTION'),
  (102, 2, 'STAGING'),
  (103, 2, 'UAT'),
  (104, 2, 'DEV'),
  (201, 3, 'DOCKER_IMAGE'),
  (202, 3, 'FAT_JAR'),
  (203, 3, 'GIT_SOURCE'),
  (301, 4, 'MAVEN'),
  (302, 4, 'GRADLE'),
  (401, 5, 'STARTING'),
  (402, 5, 'PAUSED'),
  (403, 5, 'RUNNING'),
  (404, 5, 'COMPLETED'),
  (405, 5, 'FAILED'),
  (501, 6, 'GITHUB'),
  (502, 6, 'GITLAB'),
  (503, 6, 'BITBUCKET');
