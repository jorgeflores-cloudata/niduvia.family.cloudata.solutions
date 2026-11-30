# Faro de Cloudata server 1.0.3

Python 3.11 or later, FastAPI and PostgreSQL. The parent API and device API are independent of every other Cloudata product. Routes start at `/niduvia/api`; the web entry point is `/niduvia/`.

## Production setup

Install `requirements.txt` in the release virtual environment. Set the values in `.env.example` using a protected environment file, with a generated database password. Provision a dedicated database and runtime role; do not use a PostgreSQL superuser for the application.

Run migrations with a database-owner/migration role, then start the API with the restricted runtime role. There is no default password and production never auto-creates tables. The schema is versioned; the initial migration is additive and rejects a different known version instead of downgrading it.

The 1.0.2 functional audit keeps database schema version 1.0.0; no schema migration or production data rewrite is required for this patch.

```sh
PYTHONPATH=backend python -m niduvia.cli migrate
PYTHONPATH=backend python -m niduvia.cli issue-setup-token
PYTHONPATH=backend uvicorn niduvia.main:create_app --factory --host 127.0.0.1 --port 8031 --proxy-headers --forwarded-allow-ips 127.0.0.1
```

The setup command emits a one-use URL with a 30-minute expiry, held in a URL fragment so it is not sent in request logs. Open it and choose the owner's password. After the first user exists, bootstrap setup stops accepting tokens. Keep `NIDUVIA_ALLOW_REGISTRATION=false` for a private family pilot. To provision another independent family explicitly, use `create-admin`, which prompts for the password or reads it with `--password-stdin`. No password command-line argument exists.

Serve TLS at Nginx and proxy `/niduvia/` unchanged to the loopback service; do not strip the prefix. Restrict forwarded-header trust to the local proxy. The health probe is `/healthz` and does not disclose secrets. Production OpenAPI documentation is disabled.

## Security and privacy boundaries

- Parent authentication uses random opaque sessions, stored as SHA-256 digests, HttpOnly/SameSite Strict cookies, a seven-day expiry and logout revocation. Passwords use salted scrypt. All parent data access checks family ownership.
- Credential and enrollment endpoints are rate limited. Only one memory-intensive scrypt calculation can run at a time; concurrent authentication attempts receive HTTP 429 with a retry hint. Pairing codes have 60 bits of randomness, a ten-minute expiry and atomic one-use consumption. Devices have their own revocable, digest-only credentials.
- Unsafe cookie-authenticated requests validate the origin. No cross-origin CORS access is enabled. Security headers restrict scripting and embedding. The web client must use same-origin fetch.
- Event batches are idempotent, bounded to 100 entries and 300 seconds per usage sample. Timestamps must include a zone. Events older than 31 days or more than five minutes into the future are individually rejected with `timestamp_out_of_range` so an old event does not stall synchronization of an entire offline queue. Events never contain keystrokes, messages, audio or screenshots.
- Location events require an enabled child policy and a device reporting location permission. Geofence alerts are produced on inside/outside transitions. First location establishes the baseline; it does not generate an exit event.
- Daily limits and extra-time expiry use the child's IANA time zone. Usage is summed across the child's devices. Agents must keep enforcing their cached policy and queue unsent usage when offline; the server cannot verify an offline device's state.
- Policy responses also include `bonus_grants`, with each active grant's minutes and absolute UTC expiry. Clients 1.0.2 should use these expiries while offline, including after a time-zone change. `bonus_minutes` remains available for older clients.
- A usage event's `occurred_at` is the end of its interval. The server splits whole-second durations across local midnight, including daylight-saving days. An event ending exactly at midnight belongs to the previous day. Clients should use the same convention and keep IDs unchanged when retrying.
- Category filtering uses a small explicit starter domain list, not a commercial classification feed or encrypted-page inspection. Both the UI and API identify this limitation.
- In-memory rate limits reset on process restart and are per worker. Run one worker in the pilot; add shared rate limiting before horizontal scaling. The API trusts the enrolled agent's reported usage and location; this is not tamper-proof against an administrator/rooted device.
- Reports and accepted offline events cover the last 31 days, but this is not an automatic retention/deletion policy. Stored events and alerts are not automatically purged. An operator must agree a retention policy with the owner before scheduling deletion; this release does not silently delete family history.

## Downloads

`NIDUVIA_DOWNLOADS_DIR/manifest.json` contains `{"artifacts":[{"filename":"Niduvia-1.0.0-windows-x64.exe","platform":"windows","version":"1.0.0","sha256":"...","signed":false}]}`. Downloads appear only when a matching file exists with a matching SHA-256 hash. The API does not manufacture links to missing installers. Access requires a parent session. Store signing keys outside the repository.

## Development and verification

SQLite is supported only when `NIDUVIA_ENV=development` or `test`. For local testing set `NIDUVIA_DATABASE_URL=sqlite:///local.db`, `NIDUVIA_PUBLIC_URL=http://127.0.0.1:8031/niduvia` and `NIDUVIA_AUTO_MIGRATE=true`. Never use these settings for a public deployment.

```sh
PYTHONPATH=backend pytest backend/tests -q
```

To run the same suite against PostgreSQL in CI, provision a disposable PostgreSQL 15 service and a database such as `niduvia_test_ci`. Set `NIDUVIA_TEST_POSTGRES_URL=postgresql+psycopg://postgres:<test-password>@127.0.0.1:5432/niduvia_test_ci`. The fixture refuses non-loopback hosts and names without the `niduvia_test` prefix, creates a unique schema per test, and drops only that schema. It never reads `NIDUVIA_DATABASE_URL` for test selection. No PostgreSQL test may point at a production database or a tunnel to one.

The tests cover independent families, login/logout, CSRF rejection, enrollment and token revocation, event idempotency and bounds, extra time, policy conflicts, initial setup, and location consent. Database backups and restore drills are operational requirements; no live backup task is silently installed by the API.

Implementation references: [FastAPI response cookies](https://fastapi.tiangolo.com/advanced/response-cookies/), [SQLAlchemy transactions](https://docs.sqlalchemy.org/en/20/orm/session_transaction.html), and [Python scrypt](https://docs.python.org/3/library/hashlib.html#hashlib.scrypt).
