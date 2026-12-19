# DocuVault — Install Guide

Self-hosted DocuVault. ~10 minutes from a fresh server to a running install.

## What you need

- A Linux server (Ubuntu 22.04+ recommended) with:
  - Docker and `docker compose` v2 installed
  - Public ports `80` and `443` reachable (or your own reverse proxy, see
    [Use your own reverse proxy](#use-your-own-reverse-proxy))
  - At least 4 GB RAM, 20 GB free disk
- A DNS name pointing at the server (e.g. `docuvault.example.com`).
- An SMTP relay you can send mail through (any provider — Postmark, Sendgrid,
  Postal, or your existing mail server). Without one the app runs but cannot
  send invitations, password resets, or notifications.

No account or registry login is needed: the images are public on
`ghcr.io/systaro/docuvault`, for `amd64` and `arm64` servers.

On [Coolify](https://coolify.io) you need none of the steps below: paste the
compose file from [coolify.md](coolify.md).

## 1. Get the install files

Clone the repository into a working directory on the server:

```bash
git clone --depth 1 https://github.com/Systaro/DocuVault.git /opt/docuvault
cd /opt/docuvault
```

Only `docker-compose.product.yml`, `.env.example.product`, `deploy.sh` and
`nginx-proxy/uploads.conf` are used; nothing is built on the server. Run every
command below from this directory.

## 2. Configure

```bash
cp .env.example.product .env
$EDITOR .env
```

Fill in every line marked **required** at minimum. Generate strong secrets
where indicated (`openssl rand -base64 48`). The fields that *must* be set:

- `PUBLIC_HOSTNAME` (e.g. `docuvault.example.com`)
- `DB_PASSWORD`, `JWT_SECRET`, `REDIS_PASSWORD`, `MINIO_ROOT_PASSWORD`

Strongly recommended: `MAIL_HOST`, `MAIL_PORT`, `MAIL_USERNAME`, `MAIL_PASSWORD`
(your SMTP relay). Without them DocuVault runs, but sends no invitations,
password resets or notifications. You can also set them later under
Admin → Settings → Email.

You do **not** set an admin account in `.env`. The first admin is created in
the browser via the setup wizard the first time you visit your instance.

`PUBLIC_URL` (defaults to `https://$PUBLIC_HOSTNAME`) must be exactly the URL
people open in the browser. It is also the OAuth issuer for MCP clients, so a
mismatch (wrong scheme, extra path, a different hostname) stops Claude Code
and other MCP clients from connecting, while the web UI keeps working.

## 3. Install

```bash
./deploy.sh
```

Without an argument this installs the newest release and records its version
number. Give a version (`./deploy.sh v0.8.3`) to pin one; `edge` follows the
main branch and is not meant for production.

This will:

1. Pull the images for backend and frontend from `ghcr.io/systaro/docuvault`.
2. Start everything. On an empty database the backend creates the schema
   itself; on later starts it applies the migrations of the new version.
3. Bring up nginx-proxy + acme-companion, which request a Let's Encrypt cert
   for `PUBLIC_HOSTNAME` automatically (this can take 30–90 seconds).
4. Poll the backend health endpoint until it reports OK.

If the health check fails, `deploy.sh` prints the last 80 lines of backend
logs and starts the exact images that ran before, even when both versions
share a tag such as `latest`. On a fresh install nothing ran before, so the
new containers stay up but unhealthy; see *Troubleshooting* below.

A rollback restores the images, not the database. If the failed version had
already migrated the schema, restore the postgres dump from the backup folder
the script prints.

### Use your own reverse proxy

If the server already runs a reverse proxy (Caddy, Traefik, a host nginx),
leave out the bundled one and keep ports 80 and 443 for yours. In `.env`:

```bash
BUNDLED_PROXY=false
FRONTEND_BIND=127.0.0.1:8080
```

`deploy.sh` then starts neither nginx-proxy nor acme-companion, and the app
answers on `127.0.0.1:8080`. Point your proxy at that address for every path
(not only `/api/`), terminate TLS there, and:

- accept request bodies of 200 MB (uploads),
- pass WebSocket upgrades on `/api/` (live collaboration),
- keep the original `Host` header and set `X-Forwarded-Proto` (Caddy and
  Traefik do both by default).

The health check of `deploy.sh` then goes through `PUBLIC_URL`, so the proxy
must already serve it. Caddy, for example:

```
docuvault.example.com {
    reverse_proxy 127.0.0.1:8080
    request_body {
        max_size 200MB
    }
}
```

## 4. Create the administrator (first-time setup)

Visit `https://<PUBLIC_HOSTNAME>`. On a fresh install the app redirects you
to `/setup`, where you create the first administrator account in the browser
(name, email, password). Once submitted, you're logged in and dropped on the
dashboard.

The setup endpoint stops working as soon as any user exists, so it cannot be
used to take over an existing install. Additional users are invited from the
admin panel.

Health endpoint (returns `{"status":"UP"}` once everything is ready):

```bash
curl https://<PUBLIC_HOSTNAME>/api/actuator/health
```

## 5. Upgrade

When a new version is released, update the install files and run the script
without a version:

```bash
git pull
./deploy.sh
```

Without a version, `deploy.sh` looks up the newest release on GitHub and does
nothing if that one already runs, so it is safe to run on a schedule (cron,
systemd timer). Give a version (`./deploy.sh v0.8.3`) to pin one or to go back.

Same script. It backs up postgres, MinIO and the repositories before pulling,
swaps the images, polls health, and rolls back automatically if the new
version fails to start. Backups live under `./backups/` (last 10 retained by default).

## 6. Backup & restore

Backups are taken automatically before every `deploy.sh` run. Each backup is
a folder under `./backups/` containing:

- `postgres.sql`: full database dump. The deploy stops before changing
  anything if the dump is incomplete or postgres is not running.
- `minio_data.tar.gz`: uploaded files (logos, attachments)
- `backend_data_repos.tar.gz`: the Git repositories of all spaces
- `meeting-bot_data_recordings.tar.gz`: in-progress meeting recordings, if the
  bot runs
- `previous-version.txt` and `previous-images.txt`: what ran before the upgrade

Every mount of those containers is archived, whether it is a Docker volume or a
folder on the host.

To restore postgres from a backup:

```bash
docker compose -f docker-compose.product.yml exec -T postgres \
  psql -U docuvault docuvault < backups/<TIMESTAMP>/postgres.sql
```

To go back to an earlier release manually:

```bash
./deploy.sh v0.8.0
```

We recommend an off-server backup of the `./backups/` directory as well —
local backups don't help if the server itself is lost.

## Troubleshooting

**Let's Encrypt cert never appears.**
Verify ports 80 + 443 are publicly reachable and DNS resolves to this server:

```bash
docker logs docuvault-acme --tail=50
```

Common cause: the domain doesn't resolve to this server yet, or a firewall
is blocking port 80 (Let's Encrypt uses HTTP-01 challenge).

**Health check fails with HTTP 502.**
Backend probably crashed on startup. Look at:

```bash
docker compose -f docker-compose.product.yml logs backend --tail=100
```

Most common causes: bad `JWT_SECRET` (too short), wrong `DB_PASSWORD`, or
postgres not yet ready (deploy.sh waits, but may need longer with slow disk).

**Pulling images fails.**
The public images need no login. If `deploy.sh` still tries one, remove
`DOCUVAULT_REGISTRY_USER` and `DOCUVAULT_REGISTRY_TOKEN` from `.env`. When you
pull from your own registry (`DOCUVAULT_IMAGE_PREFIX`), test the login by hand:

```bash
echo "$DOCUVAULT_REGISTRY_TOKEN" | docker login "$DOCUVAULT_REGISTRY_HOST" \
  -u "$DOCUVAULT_REGISTRY_USER" --password-stdin
```

**Email not sending.**
The SMTP relay probably rejects the `HELO` name. Set `MAIL_SMTP_LOCALHOST`
to your `PUBLIC_HOSTNAME` in `.env` and restart:

```bash
docker compose -f docker-compose.product.yml up -d backend
```

**MCP client cannot connect (OAuth discovery fails, "authentication failed").**
The client fetches `https://<host>/.well-known/oauth-protected-resource` and
`/.well-known/oauth-authorization-server` from the *site root*. The frontend
container answers both by forwarding them to the backend, so this works out
of the box with the bundled nginx-proxy. With your own reverse proxy, make
sure every path (not only `/api/`) reaches the frontend container, and that
`PUBLIC_URL` in `.env` equals the URL the client is configured with. Check:

```bash
curl -s https://<host>/.well-known/oauth-authorization-server
```

A JSON document with `authorization_endpoint`, `token_endpoint` and
`registration_endpoint` means discovery works; an HTML page means the request
never reached the backend.

**Word documents have no Edit button.**
Editing Word documents needs the optional document server: set
`OFFICE_JWT_SECRET` in `.env` and run `./deploy.sh` (details in
[office-editing.md](office-editing.md)). The button is also hidden on phones and
for people who may not write to the space. If the editor opens but reports that
it cannot download the document, the document server cannot reach the backend:
check `OFFICE_BACKEND_URL` and that both run in the same compose project.

**Editors do not see each other / "Offline · reconnecting" never clears.**
Live collaboration runs over a WebSocket at `/api/live`. The bundled
nginx-proxy and frontend container pass it through. With your own reverse
proxy, allow the upgrade on `/api/` (nginx: `proxy_http_version 1.1`,
`proxy_set_header Upgrade $http_upgrade`, `proxy_set_header Connection "upgrade"`)
and keep its idle timeout above 30 seconds. Without the socket the editor still
works, one person at a time. See [live-collaboration.md](live-collaboration.md).

**Where do logs live.**
All container logs go through Docker:

```bash
docker compose -f docker-compose.product.yml logs <service> --tail=200 -f
```

Backend application logs are inside the backend container at `/app/logs/`
if you've enabled file logging via `LOGGING_FILE_NAME`.

## Support

- Bug reports / install help: open an issue at https://github.com/Systaro/DocuVault/issues
- Security disclosure: see [SECURITY.md](../SECURITY.md)
- Status of your install: `docker compose -f docker-compose.product.yml ps`
