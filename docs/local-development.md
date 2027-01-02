# Run the backend locally

Run commands from this repository root unless a step gives another directory.

## Run it

Needs **JDK 25**. Use the Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows) — no local Maven
needed.

```bash
./mvnw spring-boot:run     # starts on http://localhost:8080 (needs the local database, below)
./mvnw clean test          # build + run tests + coverage report
./mvnw clean package       # build the runnable jar
```

The Maven wrapper limits artifact downloads to two concurrent requests. It retries HTTP 429
responses after 15 seconds, increasing the delay up to 60 seconds. When Maven Central sends a
`Retry-After` header, Maven honors that delay. These settings apply to local, Docker, and CI builds
that use `./mvnw`.

## Local database (PostgreSQL in Docker)

Needs Docker (Docker Desktop, OrbStack, or Colima). The database is defined in `compose.yaml`.

```bash
cp .env.example .env       # once; then set POSTGRES_PASSWORD and DATA_ENCRYPTION_KEY in .env
openssl rand -base64 32    # generates a value for DATA_ENCRYPTION_KEY
docker compose up -d       # start PostgreSQL 18 on localhost:5433
docker compose ps          # STATUS should show "healthy"
docker compose down        # stop (data is kept)
docker compose down -v     # stop and delete all local data
```

Connect: host `localhost`, port `5433`, database and user `disease_prediction`, password from
`.env`. Port 5433 is used so it doesn't clash with a PostgreSQL already installed on 5432. `.env`
holds your local password and is gitignored, so never commit it.

**Field-level encryption.** Personal data (`users.full_name`, `patients.date_of_birth`) is stored
encrypted with AES-256-GCM, using the key in `DATA_ENCRYPTION_KEY`. The backend refuses to start
without a valid key. If you lose or change the key, existing encrypted values can no longer be read;
for local development, `docker compose down -v` resets the database.
