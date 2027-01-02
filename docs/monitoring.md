# Check runtime workflow monitors

The handwritten monitors observe report state transitions and persisted assessment follow-up. Domain
methods still reject invalid operations.

## Run the focused suite

With JDK 25 available, run from the backend repository root:

```bash
./mvnw -Dtest=WorkflowMonitoringTest test
```

Run `./mvnw clean test` with Docker for the full backend suite. The
[monitoring test folder](../src/test/java/com/diseaseprediction/monitoring/) checks legal entries,
forbidden entries, unexpected results, and follow-up round counts.

## Inspect logs locally

Successful monitor checks log at DEBUG. Violations log at WARN. To include success messages during a
local run, set the logger explicitly:

```bash
./mvnw spring-boot:run -Dspring-boot.run.arguments=--logging.level.com.diseaseprediction.monitoring=DEBUG
```

Restore the normal log level after the check. The monitors record operation, state, and round
metadata. Keep patient data out of new messages.

The
[lab report](https://github.com/Disease-Prediction-ASET26/disease-prediction-docs/blob/main/organizatorial/mop.md)
explains the safety properties and instrumentation.
