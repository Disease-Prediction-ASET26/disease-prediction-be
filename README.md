# Disease Prediction backend

The Java 25 and Spring Boot backend owns application access, profiles, assessments, reports,
invitations, and appointments. It stores data in PostgreSQL and calls the Python prediction service
over HTTP.

The [OpenAPI contracts](src/main/resources/openapi/) define the API. Maven generates the interfaces
and data transfer objects. Change the contracts and regenerate; generated code is overwritten on
each build.

## Before you start

- Install Java Development Kit (JDK) 25 and start Docker.
- Use the checked-in Maven wrapper, `./mvnw` (`mvnw.cmd` on Windows).
- Prediction requests need the
  [prediction service](https://github.com/Disease-Prediction-ASET26/disease-prediction-ai).
- For all application containers, use the
  [Docker repository](https://github.com/Disease-Prediction-ASET26/disease-prediction-docker).

## Quick start

If you already have local Hanko data from version 3.1, follow the
[local Hanko upgrade steps](docs/security.md#upgrade-an-existing-local-hanko-database) before
starting the updated services.

1. From this repository root, copy the example configuration:

   ```bash
   cp .env.example .env
   ```

2. Set `POSTGRES_PASSWORD`, `DATA_ENCRYPTION_KEY`, and `HANKO_SECRETS_KEY` in `.env`. Use separate
   Base64-encoded 32-byte values for the two keys. See [local setup](docs/local-development.md).
   Keep this file out of Git.
3. From this repository root, start the local dependencies and backend:

   ```bash
   docker compose up -d
   ./mvnw spring-boot:run
   ```

The backend listens on `http://localhost:8080`. PostgreSQL uses `localhost:5433`, Hanko uses
`http://localhost:8100`, and Mailpit shows local email at `http://localhost:8025`.
`PREDICTION_SERVICE_BASE_URL` defaults to `http://localhost:8000`.

## Common commands

Run from this repository root:

| Task                                  | Command                   |
| ------------------------------------- | ------------------------- |
| Start the backend                     | `./mvnw spring-boot:run`  |
| Run tests and create coverage         | `./mvnw clean test`       |
| Build the Java archive                | `./mvnw clean package`    |
| Apply code formatting                 | `./mvnw spotless:apply`   |
| Generate API code                     | `./mvnw generate-sources` |
| Stop local dependencies and keep data | `docker compose down`     |

Tests use Testcontainers and need Docker. Coverage is written under `target/site/jacoco/`. Keep the
encryption key stable while using an existing database; replacing it prevents reads of previously
encrypted values.

## Documentation

- [Backend guides](docs/): setup, API changes, authentication, containers, and telemetry.
- [Application source](src/main/): services, contracts, configuration, and database migrations.
- [Tests](src/test/): unit, API, database, access-control, and monitoring suites.

## Related documentation

- [Project overview and architecture](https://github.com/Disease-Prediction-ASET26/disease-prediction-docs/tree/main/project).
- [Lab work and models](https://github.com/Disease-Prediction-ASET26/disease-prediction-docs/tree/main/organizatorial).
