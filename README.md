# Disease Prediction — Backend

Java 25 / Spring Boot backend for the Disease Prediction system. The API is **contract-first**:
OpenAPI specs under `src/main/resources/openapi/` are the source of truth, and the API interfaces
and DTOs are generated from them at build time.

## Run it

Needs **JDK 25**. Use the Maven wrapper (`./mvnw`, or `mvnw.cmd` on Windows) — no local Maven needed.

```bash
./mvnw spring-boot:run     # starts on http://localhost:8080 (needs the local database, below)
./mvnw clean test          # build + run tests + coverage report
./mvnw clean package       # build the runnable jar
```

The Maven wrapper limits artifact downloads to two concurrent requests. It retries HTTP 429
responses after 15 seconds, increasing the delay up to 60 seconds. When Maven Central sends a
`Retry-After` header, Maven honors that delay. These settings apply to local, Docker, and CI builds
that use `./mvnw`.

## Appointments

Choose **Clinic** when inviting a doctor. Use a fictional Iași preset for testing or
**Enter another clinic** for a real public name and address. The doctor inherits the invitation's
clinic on acceptance. Each published slot stores its own address. No environment variable is needed.

Flyway V11 and V12 assign existing doctors their most recent usable slot address or Demo Clinic Copou.
The demo options are Copou, Centru and Păcurari. V12 keeps booked visits and custom addresses unchanged. Verify locations before real use.

Verified doctors publish 30-minute slots in **Schedule**, one at a time or a day together through
`POST /api/doctor/slots/batch`. A batch holds up to 50 starts on one Bucharest date. Invalid input
creates nothing. Existing slots, bookings and times the doctor closed are skipped and reported, so
a retry is safe. List a closed time in `reopen` to publish it again.

Patients choose a month and specialty in **Appointments** and confirm with active consent. Times
display in Europe/Bucharest. Booking never sends a report. Both roles can cancel before the visit starts.
There are no email notices yet. Review changes in the calendar.

See the [OpenAPI contract](src/main/resources/openapi/appointment-api.yaml) and run
`./mvnw test -Dtest=AppointmentIntegrationTest,BatchPublicationIntegrationTest` with Docker for the PostgreSQL booking tests.

## Docker

The backend needs PostgreSQL and a 32-byte Base64 `DATA_ENCRYPTION_KEY` to
start. It also needs the AI service for prediction requests. Docker image
builds skip tests; run the backend tests separately as described below.

| File | Use | Runtime |
| --- | --- | --- |
| `Dockerfile.local` | Run Maven and the backend for local development. | JDK 25 |
| `Dockerfile.dev` | Build a layered JAR and run a dev image. | JDK 25 |
| `Dockerfile.prod` | Build the same layered JAR for production. | JRE 25 |

All three listen on port `8080` in the container. The local image starts Maven;
the dev and production images start the packaged JAR as a non-root user.

### Run the full stack

Follow the [shared Docker setup](https://github.com/Disease-Prediction-ASET26/disease-prediction-docker)
to configure local secrets, PostgreSQL, and the AI model files. Keep the app
repositories as sibling directories. From `disease-prediction-docker`, run:

```bash
docker compose --profile local up --build
```

The backend is at `http://localhost:8080`. Compose mounts this repository at
`/workspace` and uses `Dockerfile.local`. Restart the backend container after
source changes. To check the packaged images, use the `dev` or `prod` profile:

```bash
docker compose --profile dev up --build
docker compose --profile prod up --build
```

Run one profile at a time. The backend ports are `18080` for dev and `28080`
for production. Run `docker compose --profile local down` to stop the local
stack; use the matching profile for the other stacks. Data is kept. The
production profile is a local image check, not a cluster deployment.

### Build and run a backend image

From this repository, build the image you want to check:

```bash
docker build -f Dockerfile.local -t disease-prediction-be:local .
docker build -f Dockerfile.dev -t disease-prediction-be:dev .
docker build -f Dockerfile.prod -t disease-prediction-be:prod .
```

To run the dev image with this repository's local PostgreSQL, first configure
`.env` and start the database as described in [Local database](#local-database-postgresql-in-docker).
Then run:

```bash
docker run --rm --name backend-check \
  --network disease-prediction-be_default \
  --env-file .env \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/disease_prediction \
  -p 127.0.0.1:18080:8080 disease-prediction-be:dev
```

This example uses the default database name and Compose project name. Adjust
the URL and network if you changed them. Stop the container with Ctrl+C. The
database stays running until `docker compose down`. Replace `:dev` with `:prod`
to check the production image. For predictions, connect an AI service and set
`PREDICTION_SERVICE_BASE_URL` to its address on the same network, or use the
full stack above.

### CI image versions

The shared CI workflow reads the backend's SemVer release version from the root `<version>` in
`pom.xml`. Keep it in strict `X.Y.Z` form, without Maven's `-SNAPSHOT` suffix. CI publishes
`X.Y.Z` from `main`; bump the version before merging a change that needs a new production image.
On `develop`, CI publishes `X.Y.Z-dev.<shortsha>.<run>.<attempt>`. Pull requests use
`X.Y.Z-pr.<number>.<shortsha>.<run>.<attempt>`. GitOps deploys the readable tag with its SHA-256
digest, for example `ghcr.io/disease-prediction-aset26/disease-prediction-be:0.0.1@sha256:<digest>`.

Backend tests use Testcontainers and need the host Docker daemon. Run them from
this repository on the host as described in [Tests and coverage](#tests-and-coverage).

## Prediction service

`POST /api/assessments` calls the Python service at
`PREDICTION_SERVICE_BASE_URL` (default `http://localhost:8000`) using
`POST /predict`. The backend combines free text with checklist symptoms and
their severity and duration, then maps the AI response to the frontend API
contract. It requests the top five results. Requests allow up to 2,048 free-text
characters, 50 symptom entries, and 64 characters per entry. The AI service
rejects descriptions that exceed its 512-token model window instead of analysing
only a truncated prefix. The HTTP client uses a 2-second connect timeout and a
90-second response timeout.

Red-flag assessments return immediately with `emergencyDetected: true` and no
prediction result. If the service cannot recognise any symptom, the backend
returns 422. Network failures return 503; other prediction-service errors
return 502. Set `PREDICTION_SERVICE_BASE_URL=http://ai:8000` in Kubernetes or
use the matching service name in the Docker Compose profile.

## Request telemetry

The application can expose Prometheus metrics on a separate management port.
Set `MANAGEMENT_PORT` to a private, nonzero port different from the application
port and allow only the monitoring agent to reach it. The default `-1`
disables the listener. Only `GET /actuator/prometheus` is exposed without
authentication, and only on that distinct port.

Set `TRACING_ENABLED=true` to export sampled OpenTelemetry traces. Set
`TRACING_ENDPOINT` to the private collector's complete `/v1/traces` URL and
`TRACING_SAMPLE_RATE` between `0` and `1` (default `0.1`). The exporter uses a
bounded asynchronous queue. It validates the framework's HTTP method, route and
status tags, then exports only canonical HTTP attributes and reviewed API route
templates. Known prediction and identity
client calls use fixed operation names. Prediction client spans include the
HTTP method when present, for example `POST /predict` and
`POST /predict/followup`. Server span names include the method when available
and one of the reviewed `/api/...` route templates. A server-request-only
tracing handler owns Spring's servlet observation span and extracts its W3C
parent. The request completion filter annotates that span through the request
observation context, so it does not depend on whichever nested span is current.
Spring's HTTP metrics and the existing client and internal tracing handlers
remain enabled. If no server observation exists, the filter creates one sampled
`SERVER` span using only the W3C parent context and ends it after the response,
including async completion. Both paths stamp validated method, route template,
response status, and actor pseudonym. When method metadata is absent, an exact
reviewed route or path template is used alone. URLs, query
strings, SQL, exception messages, stacks, trace state, and unknown attributes
are removed. Error spans may retain the exception's simple class name as
`exception.type` and the first application class and line as
`exception.location`. The exporter extracts these from at most one in-memory
exception event, then removes all events before export. It never exports the
exception message, full stack, source file path, or method text. Unknown routes
keep a generic span name.
Sampled requests return the validated trace ID from that server span in the
`X-Trace-Id` response header. The header is omitted for unsampled or invalid
contexts; the backend does not echo a caller-supplied trace ID directly.
After Hanko session validation and the account-status check, authenticated
requests with a canonical UUID subject may include `enduser.pseudo.id` on the
server span and in request-scoped log correlation. It is `usr_` plus a 128-bit
HMAC-SHA256 pseudonym, using a domain-separated key derived from
`DATA_ENCRYPTION_KEY`. The raw subject, email, and token are not exported or
logged. The pseudonym is not added to metrics and changes if
`DATA_ENCRYPTION_KEY` changes. Keep request bodies and personal data out of
logs and any new instrumentation.
The console log correlation pattern renders trace and span IDs so Grafana can
link sampled request logs to a trace. It includes a validated `actor_id` only
for authenticated requests, using a keyed pseudonym; anonymous requests do not
emit an empty or redacted actor field. Unsampled traces may not be retained.
Each completed HTTP request logs only its allowlisted method and route template,
numeric response status, and elapsed milliseconds. If Spring Security rejects
a request before MVC selects a handler, the filter matches its path only against
the same finite route templates and never logs path values. Unknown methods are
logged as `unknown`; unapproved routes use `/unmatched`. A validated actor
pseudonym appears as `actor_id` in the correlation prefix after authentication.
Expected 4xx responses log at INFO; 5xx responses log at ERROR. A 5xx with a captured
exception adds its bounded exception class and first application class and line with the fixed category
`request_exception`; a 5xx without one uses `handled_server_error`. These logs
never include exception messages, stacks, filesystem paths, request URLs, query
strings, headers, or bodies. Successful report and follow-up lifecycle checks
log at DEBUG; invariant violations remain WARN.

Assessment traces add fixed spans for patient lookup, assessment persistence,
and report sending. The `disease_prediction_backend_stage_duration` histogram
and `disease_prediction_backend_stage_failures_total` counter use the same six
fixed stage names; their only label is `stage`. Recognized 4xx outcomes are not
stage failures; 5xx and unclassified exceptions are. The AI call has its own
client span with its safe route and upstream status, while the HTTP request
metric remains the per-endpoint latency view. No patient or clinical values are
stage attributes or metric labels.
HTTP server metrics use the same reviewed route templates for their `uri` label,
including requests that security rejects before MVC mapping. Unapproved paths use
`UNKNOWN` and never add request path values to metric labels.

Authenticated clients may report `POST /api/telemetry/client-errors`. Existing
reports use exactly `kind`, `error_type`, and `route_group`. API response errors
use those fields plus an optional `failed_trace_id`, which must be a nonzero,
lowercase 32-character trace ID when present and is omitted when the failed
response had no valid one; their `error_type` is `UNKNOWN`. Other extra
fields, misplaced trace IDs, and unknown values receive an empty 400 response.
Accepted reports return 204. The backend logs only the fixed enum values, a
validated actor pseudonym when available, and the API error's validated
`failed_trace_id` when sent. This ID links the browser report to the failed request log;
the telemetry submission has its own trace. Uncaught React errors, browser
errors, unhandled rejections, and API response errors log at ERROR; errors
caught by a React boundary log at WARN; recoverable React errors log at INFO.
The `disease_prediction_client_errors_total` counter uses only the `kind` and
`route_group` labels, with at most 42 combinations. Route groups are `PUBLIC`,
`ONBOARDING`, `ACCOUNT`, `PATIENT`, `DOCTOR`, `ADMIN`, and `UNKNOWN`. It does not
record messages, stacks, URLs, request bodies, or tokens.

The backend requires Logback for request-log protection. It suppresses DEBUG and
TRACE records in Spring Web, Catalina, Coyote, and Tomcat, even if a logger is
set to a more verbose level. Selected embedded Tomcat failure records and
Spring MVC's default exception-resolver records are replaced with a fixed
diagnostic. When available, that diagnostic includes a bounded logger family,
canonical method, route and status, plus the exception type and first safe
application class and line. It copies only valid current trace/span IDs and a
validated actor pseudonym into the replacement record, then restores the
caller's logging context. Tomcat may log a failure after the request trace has
closed, so that replacement may have no trace ID. The original message,
exception, and causes are discarded.
Access-audit and bootstrap-invitation failures use the same safe details.

This protection sanitizes Tomcat/container and Spring Web `WARN`/`ERROR` records,
along with fixed request-bearing resolver categories, before appenders see them.
Expected MVC 4xx validation and not-found records are written at INFO; request
completion already records the canonical route, status, and duration. Other
framework warnings and all errors keep their severity. It drops `TRACE`/`DEBUG`
records from those framework packages. It does not
cover all application, library, SQL, authentication, or access logs. Do not log
request data in those paths or enable verbose logging for them. Review logging
when adding interceptors or changing exception handling. The application
checks at startup that Logback is active and Java Util Logging (JUL) routes through
the SLF4J bridge. It rejects custom JUL configuration files, configuration classes,
and log managers. Modifying the JDK's default JUL configuration, adding handlers
later, changing logger parents, or replacing the logging backend is unsupported. A normal Logback
context reset reinstalls the filter, but there can be a gap during the reset;
do not reset or reload logging while requests are active. Directly clearing
the filter list is unsupported. Other server containers and nonstandard logging
configurations have not been tested. The filter does not change HTTP response
handling.

The tracing integration test uses separate local prediction and collector stubs to
check that the prediction client continues during collector failures and that new
exports resume. It also checks a public MVC request against the reviewed route
allowlist. It does not exercise authenticated assessment persistence.

## Tests and coverage

The tests need **Docker running**: database tests use [Testcontainers](https://testcontainers.com)
to start a throwaway PostgreSQL 18, run the Flyway migrations on it, and delete it afterwards.
They don't touch your local development database.

`./mvnw clean test` (or `./mvnw verify`) also writes a **JaCoCo coverage report**:

- `target/site/jacoco/index.html`: open in a browser for coverage per package, class and line.
- `target/site/jacoco/jacoco.xml`: the same data for tools such as SonarQube.

Classes generated from the OpenAPI spec are excluded from the report. No minimum coverage is
enforced yet.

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
`.env`. Port 5433 is used so it doesn't clash with a PostgreSQL already installed on 5432.
`.env` holds your local password and is gitignored, so never commit it.

**Field-level encryption.** Personal data (`users.full_name`, `patients.date_of_birth`) is
stored encrypted with AES-256-GCM, using the key in `DATA_ENCRYPTION_KEY`. The backend refuses to
start without a valid key. If you lose or change the key, existing encrypted values can no longer
be read; for local development, `docker compose down -v` resets the database.

## Authentication (Hanko)

Every `/api/**` request needs a Hanko session token in `Authorization: Bearer <token>`
(MDD Iteration 6). Without one the API answers 401. The backend:

1. checks the token offline: RS256 signature against Hanko's JWKS, expiry, issuer and audience;
2. asks Hanko (`POST /sessions/validate`) whether the session is still active, so logout and
   revocation work before the token expires. The answer is reused for 60 seconds per session.
   An uncached request is refused with 503 if Hanko cannot be reached. A cached active result
   remains usable until its cache expiry;
3. loads the user by the token's `sub` claim (`users.identity_id`) and uses the role stored in this
   database. Roles never come from the token or the request.

The token must contain a verified primary email before the user can create or access a profile,
change consent or submit an assessment. If the email is missing or unverified, the API responds
with `email-not-verified`: 400 for onboarding and 403 for existing profile operations. Verify the
email in Hanko and obtain a new session token before retrying. This also applies to accounts created
during the development demo; their data is not deleted. The backend checks the claim in the token,
not the current email state in Hanko. A previously issued token may contain stale claims until it
expires or its session is revoked.

An environment can quarantine known unsafe Hanko user IDs. A quarantined subject gets 403
`account-quarantined` for application API requests, even if the email claim is verified. This
does not disable the account or remove its Hanko credentials. Verification alone does not make
credentials enrolled during an unsafe registration period trustworthy.

To enable quarantine, set `HANKO_QUARANTINE_ENABLED=true` and set `HANKO_QUARANTINE_FILE` to
a mounted secret file containing one canonical Hanko public user UUID per line. The backend
fails to start if the file is missing, empty, malformed or over 128 KiB. The file is read at
startup; restart all backend replicas after changing it. Protect the subject list and keep it
out of Git and logs. Leave quarantine disabled in environments that do not need it. Recovery
requires a separately verified identity and an operator-reviewed data migration; do not simply
remove an old subject after email verification.

On the first verified login there is no profile yet: `GET /api/me` returns 404, then `POST /api/me` creates
the patient profile and records consent. `POST /api/assessments` needs a patient with an active
consent.

Assessments are stored (MDD Iteration 7): the input, the follow-up state and the latest result
are kept encrypted in `assessments`, each with a `DRAFT` report in `reports`. The follow-up loop
sends `assessmentId` and the answer to `POST /api/assessments/followup`; the server keeps the
symptom sets. `GET /api/assessments` lists the patient's assessments and
`GET /api/assessments/{id}` opens one. Reading needs a verified email but no active consent, and
only the owner can open an assessment: another patient's id and an unknown id both get 404
`assessment-not-found`. Errors are `application/problem+json` with a `code` such as `profile-required` or
`consent-required`.

### Local Hanko

`docker compose up -d` also starts a local Hanko (v3.1.0, the version deployed in the cluster),
its own database, and [Mailpit](https://mailpit.axllent.org/), which catches the passcode emails.
Set `HANKO_SECRETS_KEY` in `.env` first (`openssl rand -base64 32`).

| Service | URL |
| --- | --- |
| Hanko public API | http://localhost:8100 |
| Mailpit (passcode emails) | http://localhost:8025 |

The backend defaults match this local Hanko (issuer `http://localhost:8100`, audience
`pocket-doc-local`), so `./mvnw spring-boot:run` needs no extra settings. Signup is enabled,
passkeys work for `http://localhost:5173`, and Google login is not configured locally.
`docker compose down -v` deletes all local Hanko users. The configuration is in
`local/hanko/config.yaml`.

To use another Hanko instance, set these variables (the dev values are in the docs repo,
`mdd/iteration6/README.md`, "Environments"):

| Variable | Local default |
| --- | --- |
| `HANKO_ISSUER` | `http://localhost:8100` |
| `HANKO_JWKS_URI` | `http://localhost:8100/.well-known/jwks.json` |
| `HANKO_AUDIENCE` | `pocket-doc-local` |
| `HANKO_API_URL` | `http://localhost:8100` |
| `HANKO_SESSION_CHECK_TTL` | `60s` |

### Personal Data Access Guard (AOP)

Two annotations in `security/access` guard service methods that touch personal or health data:

- `@RequiresActiveConsent`: `ConsentAspect` runs `ProfileService.requireConsentingPatient()`
  before the method, so only a patient with a verified email and an active consent gets in (403
  `consent-required` otherwise). Use it instead of calling the check in the method body.
- `@AuditedAccess(action = ..., resource = ...)`: `AccessAuditAspect` writes one row per call to
  `access_audit_events` with the outcome `ALLOWED`, `DENIED` (any 401/403) or `FAILED`, and a
  reason code. Rows hold the user id and role only. The table is append-only: triggers reject
  `UPDATE`, `DELETE` and `TRUNCATE`.

- `@OwnedResource(resource = ..., id = "#assessmentId")`: `OwnershipAspect` lets only the owner of
  that record through, using an `OwnershipResolver` for the resource type. Refusals answer 404 and
  are audited as `DENIED` with reason `not-owner` or `unknown-resource`.

```java
@AuditedAccess(action = AccessAction.READ, resource = ResourceType.ASSESSMENT,
        resourceId = "#assessmentId")
@OwnedResource(resource = ResourceType.ASSESSMENT, id = "#assessmentId")
public AssessmentDetail getAssessment(UUID assessmentId) { ... }
```

`resourceId` names the record in the audit row; after the call, `#result` holds the return value.

The order is audit, consent, ownership, so the audit records the refusals of the other two. Spring AOP
only sees calls from outside the bean. Requests refused earlier by the security filter chain are
not audited. To look at the local audit trail:

```bash
docker exec -it disease-prediction-postgres psql -U disease_prediction -d disease_prediction \
  -c "SELECT occurred_at, actor_role, action, resource_type, outcome, reason_code FROM access_audit_events ORDER BY occurred_at;"
```

Design, implementation notes and limits: docs repo, `mdd/iteration6/README.md`, Part B.

## Develop

1. Branch off `develop` (e.g. `feat/my-change`).
2. Make your change. If you touch an API, follow the contract-first steps below.
3. Format before committing:
   ```bash
   ./mvnw spotless:apply
   ```
4. Run the tests, then open a PR into `develop`.

### Contract-first API changes

The source of truth is the OpenAPI spec(s) in `src/main/resources/openapi/`.

1. Edit the spec.
2. Regenerate (any build goal does it; or run it directly):
   ```bash
   ./mvnw generate-sources
   ```
   Generated API interfaces and DTOs land under `target/generated-sources/`
   (packages `com.diseaseprediction.api` / `.api.model`).
3. Update your controllers / services to match the regenerated interface.

> Don't edit the generated classes by hand — they are overwritten on every build. Change the spec.

## Conventions

- **Controllers** stay thin — they implement the generated API interface and delegate to a service.
  Keep validation and business logic in the service layer, not the controller.
- **Formatting:** google-java-format (AOSP style) via Spotless (`./mvnw spotless:apply`).
- **Pre-commit hooks** are configured in `.pre-commit-config.yaml`:
  ```bash
  pipx install pre-commit && pre-commit install
  ```
- **Generated code is not committed** (it lives under `target/`).
