# Change and test the backend

Run commands from this repository root unless a step gives another directory.

## Tests and coverage

The tests need **Docker running**: database tests use [Testcontainers](https://testcontainers.com)
to start a throwaway PostgreSQL 18, run the Flyway migrations on it, and delete it afterwards. They
don't touch your local development database.

`./mvnw clean test` (or `./mvnw verify`) also writes a **JaCoCo coverage report**:

- `target/site/jacoco/index.html`: open in a browser for coverage per package, class and line.
- `target/site/jacoco/jacoco.xml`: the same data for tools such as SonarQube.

Classes generated from the OpenAPI spec are excluded from the report. No minimum coverage is
enforced yet.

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
   Generated API interfaces and DTOs land under `target/generated-sources/` (packages
   `com.diseaseprediction.api` / `.api.model`).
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
