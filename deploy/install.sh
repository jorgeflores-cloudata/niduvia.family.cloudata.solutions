#!/usr/bin/env bash
# Run as root inside the reviewed release directory. Adds only Niduvia resources.
set -euo pipefail
umask 077
RELEASE=$(pwd -P)
[[ "$RELEASE" == /opt/niduvia/releases/* ]] || { echo 'Run from /opt/niduvia/releases/<version>'; exit 1; }
[[ -f backend/niduvia/main.py && -f web/index.html ]] || { echo 'Incomplete release'; exit 1; }
command -v python3 >/dev/null
command -v psql >/dev/null
id niduvia >/dev/null 2>&1 || useradd --system --home /var/lib/niduvia --create-home --shell /usr/sbin/nologin niduvia
install -d -m 0750 -o root -g niduvia /etc/niduvia
install -d -m 0750 -o niduvia -g niduvia /var/lib/niduvia /var/lib/niduvia/downloads
if [[ ! -f /etc/niduvia/niduvia.env ]]; then
  existing=$(runuser -u postgres -- psql -XAt -d postgres -c "SELECT count(*) FROM pg_database WHERE datname='parental_control'")
  [[ "$existing" == 0 ]] || { echo 'Existing parental_control database requires explicit reconciliation'; exit 1; }
  password=$(python3 -c 'import secrets; print(secrets.token_urlsafe(36))')
  runuser -u postgres -- psql -Xv ON_ERROR_STOP=1 -d postgres <<SQL
CREATE ROLE parental_owner NOLOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
CREATE ROLE parental_app LOGIN PASSWORD '$password' NOSUPERUSER NOCREATEDB NOCREATEROLE;
CREATE DATABASE parental_control OWNER parental_owner;
REVOKE ALL ON DATABASE parental_control FROM PUBLIC;
GRANT CONNECT ON DATABASE parental_control TO parental_app;
SQL
  cat > /etc/niduvia/niduvia.env <<ENV
NIDUVIA_ENV=production
NIDUVIA_DATABASE_URL=postgresql+psycopg://parental_app:$password@127.0.0.1:5432/parental_control
NIDUVIA_PUBLIC_URL=https://family.cloudata.solutions/niduvia
NIDUVIA_ALLOW_REGISTRATION=false
NIDUVIA_AUTO_MIGRATE=false
NIDUVIA_WEB_DIR=/opt/niduvia/current/web
NIDUVIA_DOWNLOADS_DIR=/var/lib/niduvia/downloads
ENV
  unset password
  chown root:niduvia /etc/niduvia/niduvia.env
  chmod 0640 /etc/niduvia/niduvia.env
fi
python3 -m venv .venv
.venv/bin/python -m pip install --disable-pip-version-check -r backend/requirements.txt
chown -R root:niduvia "$RELEASE"
chmod -R a+rX,go-w "$RELEASE"
# Migrate only this database as its non-login owner through the local postgres account.
runuser -u postgres -- env NIDUVIA_ENV=production NIDUVIA_DATABASE_URL='postgresql+psycopg:///parental_control?host=/var/run/postgresql' NIDUVIA_PUBLIC_URL='https://family.cloudata.solutions/niduvia' PGOPTIONS='-c role=parental_owner' PYTHONPATH="$RELEASE/backend" "$RELEASE/.venv/bin/python" -m niduvia.cli migrate
runuser -u postgres -- psql -Xv ON_ERROR_STOP=1 -d parental_control <<'SQL'
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO parental_app;
GRANT SELECT,INSERT,UPDATE,DELETE ON ALL TABLES IN SCHEMA public TO parental_app;
GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA public TO parental_app;
ALTER DEFAULT PRIVILEGES FOR ROLE parental_owner IN SCHEMA public GRANT SELECT,INSERT,UPDATE,DELETE ON TABLES TO parental_app;
ALTER DEFAULT PRIVILEGES FOR ROLE parental_owner IN SCHEMA public GRANT USAGE,SELECT ON SEQUENCES TO parental_app;
SQL
if [[ -d artifacts/public ]]; then
  install -m 0640 -o root -g niduvia artifacts/public/* /var/lib/niduvia/downloads/
fi
previous=$(readlink -f /opt/niduvia/current || true)
ln -sfn "$RELEASE" /opt/niduvia/current
install -m 0644 deploy/niduvia.service /etc/systemd/system/niduvia.service
systemctl daemon-reload
healthy=false
if systemctl enable niduvia.service && systemctl restart niduvia.service; then
  for attempt in $(seq 1 20); do
    if curl --fail --silent http://127.0.0.1:8041/healthz >/dev/null; then healthy=true; break; fi
    sleep 1
  done
fi
if [[ "$healthy" != true ]]; then
  if [[ -n "$previous" && "$previous" != "$RELEASE" ]]; then ln -sfn "$previous" /opt/niduvia/current; systemctl restart niduvia; fi
  echo 'Health check failed; inspect journalctl -u niduvia. No Nginx changes performed.'
  exit 1
fi
echo 'Niduvia backend healthy. Configure the dedicated Nginx virtual host and HTTPS next.'
