# DocuVault on Coolify

[Coolify](https://coolify.io) runs DocuVault from one compose file: it routes
the domain, gets the certificate, generates the passwords and keeps them across
redeploys. There is no repository checkout, `.env` or `deploy.sh` involved.

## Install

1. In a Coolify project, add a resource: **Docker Compose Empty**.
2. Paste the compose file below and save.
3. Under the **frontend** service, set its domain, e.g.
   `https://docs.example.com`. Coolify also offers a generated one; whatever
   is there becomes the app's public URL.
4. **Deploy.** The first start takes one to three minutes: the backend creates
   the database schema before it reports healthy.
5. Open the domain. The setup wizard creates the first administrator.

Then, under **Admin → Settings**, add an SMTP relay (invitations, password
resets, notifications) and, if you want them, an OpenAI key (AI features) and a
GitLab token (spaces synced with GitLab). They are stored encrypted in the
database, so they need no Coolify variables.

## Compose file

```yaml
services:
  frontend:
    image: ghcr.io/systaro/docuvault/frontend:v0.10.10
    environment:
      - SERVICE_URL_FRONTEND_80
    depends_on:
      backend:
        condition: service_healthy

  backend:
    image: ghcr.io/systaro/docuvault/backend:v0.10.10
    environment:
      - SPRING_PROFILES_ACTIVE=docker
      - SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/${POSTGRES_DB:-docuvault}
      - SPRING_DATASOURCE_USERNAME=${SERVICE_USER_POSTGRES}
      - SPRING_DATASOURCE_PASSWORD=${SERVICE_PASSWORD_POSTGRES}
      - SPRING_DATA_REDIS_HOST=redis
      - SPRING_DATA_REDIS_PASSWORD=${SERVICE_PASSWORD_REDIS}
      - ENCRYPTION_KEY=${SERVICE_BASE64_64_ENCRYPTION}
      - PUBLIC_HOSTNAME=${SERVICE_FQDN_FRONTEND}
      - PUBLIC_URL=${SERVICE_URL_FRONTEND}
      - MINIO_ENDPOINT=http://minio:9000
      - MINIO_ACCESS_KEY=${SERVICE_USER_MINIO}
      - MINIO_SECRET_KEY=${SERVICE_PASSWORD_MINIO}
    volumes:
      - docuvault-repos:/data/repos
    depends_on:
      postgres:
        condition: service_healthy
      redis:
        condition: service_healthy
      minio:
        condition: service_healthy

  postgres:
    image: pgvector/pgvector:pg16
    environment:
      - POSTGRES_DB=${POSTGRES_DB:-docuvault}
      - POSTGRES_USER=${SERVICE_USER_POSTGRES}
      - POSTGRES_PASSWORD=${SERVICE_PASSWORD_POSTGRES}
    volumes:
      - docuvault-postgres:/var/lib/postgresql/data
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U $${POSTGRES_USER} -d $${POSTGRES_DB}"]
      interval: 10s
      timeout: 5s
      retries: 10

  redis:
    image: redis:7-alpine
    command: redis-server --requirepass ${SERVICE_PASSWORD_REDIS}
    volumes:
      - docuvault-redis:/data
    healthcheck:
      test: ["CMD", "redis-cli", "-a", "${SERVICE_PASSWORD_REDIS}", "ping"]
      interval: 10s
      timeout: 5s
      retries: 10

  minio:
    image: ghcr.io/coollabsio/minio:RELEASE.2025-10-15T17-29-55Z
    command: server /data --console-address ":9001"
    environment:
      - MINIO_ROOT_USER=${SERVICE_USER_MINIO}
      - MINIO_ROOT_PASSWORD=${SERVICE_PASSWORD_MINIO}
    volumes:
      - docuvault-minio:/data
    healthcheck:
      test: ["CMD", "mc", "ready", "local"]
      interval: 10s
      timeout: 5s
      retries: 10

volumes:
  docuvault-postgres:
  docuvault-repos:
  docuvault-minio:
  docuvault-redis:
```

The backend and frontend images report their own health, so they need no
`healthcheck:` here. Nothing publishes a port: Coolify's proxy reaches the
frontend on port 80 inside the stack, and the frontend forwards `/api/` to the
backend.

## Keep in mind

- **Never regenerate `SERVICE_BASE64_64_ENCRYPTION`.** It encrypts the
  settings stored in the database (SMTP password, API keys); with a new value
  they can no longer be read and have to be entered again.
- **Upgrades:** change both image tags to the new release (they must match)
  and redeploy. The backend migrates the database on start. Releases and their
  notes: [GitHub Releases](https://github.com/Systaro/DocuVault/releases).
- **Backups:** the data lives in four volumes: `docuvault-postgres` (the
  database), `docuvault-repos` (the Git repositories of all spaces),
  `docuvault-minio` (uploads, logos) and `docuvault-redis` (sessions only).
  Back up the first three.
- **MCP clients** (Claude Code and others) connect to `<your domain>/api/mcp`.
  The OAuth issuer is the frontend's domain, so change it only together with
  the clients' configuration.

## Optional parts

**Word editing** (ONLYOFFICE, about 2 GB more RAM; see
[office-editing.md](office-editing.md)): add this service, and
`- OFFICE_JWT_SECRET=${SERVICE_PASSWORD_OFFICE}` to the backend's environment.
The frontend already forwards `/office/` to it. Add its three volumes to the
`volumes:` list at the end as well.

```yaml
  onlyoffice:
    image: onlyoffice/documentserver:10.0.0
    environment:
      - JWT_ENABLED=true
      - JWT_SECRET=${SERVICE_PASSWORD_OFFICE}
      - ALLOW_PRIVATE_IP_ADDRESS=true
    volumes:
      - onlyoffice-data:/var/www/onlyoffice/Data
      - onlyoffice-lib:/var/lib/onlyoffice
      - onlyoffice-db:/var/lib/postgresql
```

**Meeting bot** *(alpha)*: copy the `meeting-bot` service from
`docker-compose.product.yml` without its `container_name` and `profiles`, and
set the same value for `MEETING_BOT_DISPATCH_TOKEN` on it and on the backend.
Setup and credentials: [meeting-bot.md](meeting-bot.md).
