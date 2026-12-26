# infra/monitoring/

Metrics, alerts and dashboards (arch 11 section 5; E7-100). No external account and no secret: everything runs in Docker.

| Path | What it is |
|---|---|
| `prometheus/rules/alerts.yml` | The alerts of arch 11 section 5.4, one rule per condition, with its thresholds |
| `prometheus/rules/business.yml` | Search-to-book conversion (requests over venue detail views) |
| `prometheus/tests/alerts_test.yml` | Every alert at its threshold (quiet) and just past it (firing) |
| `alertmanager/alertmanager.yml` | Local receiver: Mailpit. E7-101 sets the real one on the server |
| `grafana/dashboards/` | `E7GZ PS - Business` (PRD section 4.2) and `E7GZ PS - Technical` (arch 11 section 5.3) |

## Run it locally

```bash
docker compose up -d                                          # the project's own services; Mailpit receives the alerts
docker compose -f infra/monitoring/docker-compose.yml up -d
cd backend && ./gradlew bootRun --args="--spring.profiles.active=api,worker"
```

Prometheus http://localhost:9090 - Alertmanager http://localhost:9093 - Grafana http://localhost:3000 (no login) -
Mailpit http://localhost:8025. Prometheus reads the backend at port 9464. On Linux, containers cannot reach the
machine's `127.0.0.1`: also set `E7GZ_MANAGEMENT_ADDRESS=0.0.0.0`.

## Check the rules

```bash
docker run --rm -v "$PWD/infra/monitoring/prometheus:/p" -w /p/tests --entrypoint promtool prom/prometheus:v3.5.0 test rules alerts_test.yml
```

`MonitoringTest` (backend) also checks that the thresholds are the document's and that every metric named here exists.

## Alert drill

Proves the whole path: database, backend, Prometheus, Alertmanager, e-mail. Only on a local or staging database, never
production. With everything above running:

1. Make one job FAILED, in a way that changes no booking:
   ```sql
   BEGIN;
   SET LOCAL session_replication_role = replica;   -- as postgres
   INSERT INTO technical.scheduled_job (id, type, subject_type, subject_id, idempotency_key, correlation_id, due_at, status,
                                        attempt, created_at, completed_at, last_error)
   VALUES (gen_random_uuid(), 'ALERT_DRILL', 'DRILL', gen_random_uuid(), 'alert-drill', gen_random_uuid(), now(),
           'FAILED', 5, now(), now(), 'Alert drill');
   COMMIT;
   ```
2. Within a minute `DeadlineJobFailed` is firing in Prometheus (Alerts) and its e-mail is in Mailpit.
3. Remove the row (`DELETE FROM technical.scheduled_job WHERE idempotency_key = 'alert-drill'`, in the same way). The
   alert ends and a RESOLVED e-mail follows within about five minutes.

Done locally on 26 Dec 2026 (E7-100, PO decision); E7-101 repeats it on staging.

## What an alert means

- **Sev-1**: an admin alert nobody has acknowledged. Platform Admin, Alerts, has the details. It stops when
  acknowledged, so acknowledge it only once the cause is known.
- **`DeadlineJobFailed`**: a job used up its attempts. Fix the cause, then restart the job from Platform Admin
  (`POST /api/v1/admin/failed-jobs/{jobId}/restart`, a reason is required and audited).
- **Abuse signals** (`ADMIN_ATTENDANCE_ABUSE_SIGNAL`) never page anyone and never act: they are information in Platform
  Admin. Thresholds: `e7gz.abuse-signals` in `backend/src/main/resources/application.yml`.
