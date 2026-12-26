# infra/

Deployment, backups and monitoring configuration (arch 12).

- `local/` — **E7-10** — files used by `docker-compose.yml` and the tests: PostgreSQL init script (roles + empty
  `e7gz_ps` database) and the SeaweedFS S3 credentials. Local development only.
- **E7-101** — Deployment, backup and restore drill (staging + production).
- `monitoring/` — **E7-100** — Prometheus alert rules, Alertmanager, Grafana dashboards. How to run it and the alert
  drill: `monitoring/README.md`.
- **E7-109** — Store and web release readiness (dashboards online).

Owner: Sayed.
