# CrashPlay Infrastructure

Docker Compose setup for local development and self-hosted / VPC deployment (PostgreSQL 16, MinIO/S3, and Redis 7).

## Quick Start

From the `infra/` directory:

```bash
cp .env.example .env
# Update passwords/credentials in .env before running in shared or VPC environments.
docker compose up -d
```

From the repository root:

```bash
docker compose --env-file infra/.env -f infra/docker-compose.yml up -d
```

All configuration is resolved through environment variables with no hardcoded fallback credentials in `docker-compose.yml`. The PostgreSQL variables (`PG_PORT`, `PG_PRIMARY_DB`, `PG_PRIMARY_USER`, `PG_PRIMARY_PASSWORD`) match `backend/crashplay-server/.env.example`.

## Services & Default Ports

| Service | Image | Default Host Port(s) | Purpose |
| :--- | :--- | :--- | :--- |
| `postgres` | `postgres:16-alpine` | `5432` (`PG_PORT`) | Primary database (`PG_PRIMARY_DB`) |
| `minio` | `minio/minio:latest` | `9000` (`MINIO_API_PORT`), `9001` (`MINIO_CONSOLE_PORT`) | S3-compatible snapshot storage API & web console |
| `minio-init` | `minio/mc:latest` | — | One-shot init job that idempotently creates `${MINIO_BUCKET}` (`crashplay-snapshots`) |
| `redis` | `redis:7-alpine` | `6379` (`REDIS_PORT`) | Cache & replay session state (optional AOF via `REDIS_APPENDONLY`) |

## Health Checks & Status

```bash
docker compose ps
docker compose logs -f minio-init
```

- **PostgreSQL:** `pg_isready -U "$POSTGRES_USER" -d "$POSTGRES_DB"`
- **MinIO:** `mc ready local` (and `minio-init` waits until `minio` is healthy before creating `${MINIO_BUCKET}`)
- **Redis:** `redis-cli ping`

## Validation

```bash
docker compose --env-file infra/.env.example -f infra/docker-compose.yml config
```

## Teardown

Stop containers while preserving named volumes (`postgres_data`, `minio_data`, `redis_data`):

```bash
docker compose down
```

Stop containers **and delete all persisted data volumes**:

```bash
docker compose down -v
```
