-- @author Shashwat Singh
-- Initial CrashPlay PostgreSQL schema: projects, grouped issues, snapshot metadata, build artifacts, recording rules, and replay sessions.

CREATE TABLE projects (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  name            VARCHAR(120) NOT NULL,
  slug            VARCHAR(120) NOT NULL UNIQUE,
  api_key_hash    VARCHAR(128) NOT NULL,
  git_provider    VARCHAR(32),
  git_repo_url    TEXT,
  default_branch  VARCHAR(64) NOT NULL DEFAULT 'main',
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE crash_issues (
  id               UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id       UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  fingerprint      VARCHAR(64) NOT NULL,
  exception_type   VARCHAR(255) NOT NULL,
  exception_msg    TEXT,
  class_name       VARCHAR(500) NOT NULL,
  method_name      VARCHAR(255) NOT NULL,
  line_number      INT NOT NULL,
  status           VARCHAR(32) NOT NULL DEFAULT 'OPEN',
  occurrence_count BIGINT NOT NULL DEFAULT 1,
  first_seen_at    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_seen_at     TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_crash_issues_project_fingerprint UNIQUE (project_id, fingerprint)
);

CREATE TABLE crash_snapshots (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  issue_id        UUID NOT NULL REFERENCES crash_issues(id) ON DELETE CASCADE,
  environment     VARCHAR(64) NOT NULL,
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

CREATE INDEX idx_snapshots_issue_time ON crash_snapshots (issue_id, occurred_at DESC);
CREATE INDEX idx_snapshots_commit ON crash_snapshots (project_id, git_commit_sha);

CREATE TABLE build_artifacts (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  git_commit_sha  VARCHAR(64) NOT NULL,
  artifact_type   VARCHAR(32) NOT NULL,
  artifact_uri    TEXT NOT NULL,
  build_tool      VARCHAR(32),
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT uq_build_artifacts_commit_type UNIQUE (project_id, git_commit_sha, artifact_type)
);

CREATE TABLE recording_rules (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  project_id      UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
  class_pattern   VARCHAR(500) NOT NULL,
  method_pattern  VARCHAR(255) NOT NULL,
  capture_lines   JSONB NOT NULL DEFAULT '[]',
  enabled         BOOLEAN NOT NULL DEFAULT true,
  expires_at      TIMESTAMP WITH TIME ZONE,
  created_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE replay_sessions (
  id              UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  snapshot_id     UUID NOT NULL REFERENCES crash_snapshots(id) ON DELETE CASCADE,
  user_id         VARCHAR(128) NOT NULL,
  sandbox_pod_id  VARCHAR(128),
  status          VARCHAR(32) NOT NULL,
  modified_files  JSONB NOT NULL DEFAULT '{}',
  custom_stubs    JSONB NOT NULL DEFAULT '[]',
  started_at      TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
  ended_at        TIMESTAMP WITH TIME ZONE
);
