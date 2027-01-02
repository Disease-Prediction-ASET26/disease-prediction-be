# Backend metrics, traces, and logs

Use metrics to find a failing or slow endpoint, logs to read its fixed diagnostic fields, and a
trace to follow the request through the prediction service. Run commands from the backend repository
root.

For dashboards, collection health, retention, and alerts, use the
[GitOps observability guides](https://github.com/Disease-Prediction-ASET26/disease-prediction-gitops/tree/main/docs/observability).
See the
[project architecture](https://github.com/Disease-Prediction-ASET26/disease-prediction-docs/blob/main/project/architecture.md)
for the system boundaries. [Runtime monitoring](monitoring.md) covers report and follow-up lifecycle
checks.

## Configure collection

| Variable                 | Default                           | Purpose                                                                                     |
| ------------------------ | --------------------------------- | ------------------------------------------------------------------------------------------- |
| `MANAGEMENT_PORT`        | `-1`                              | A separate private Prometheus port. Use a nonzero port different from the application port. |
| `TRACING_ENABLED`        | `false`                           | Export sampled OpenTelemetry traces when `true`.                                            |
| `TRACING_ENDPOINT`       | `http://localhost:4318/v1/traces` | Full private collector URL, including `/v1/traces`.                                         |
| `TRACING_SAMPLE_RATE`    | `0.1`                             | Sampling probability from `0` to `1`.                                                       |
| `DEPLOYMENT_ENVIRONMENT` | `local`                           | Environment attached to trace resources.                                                    |

Only `GET /actuator/prometheus` is exposed without authentication, on the separate management port.
Allow only the monitoring agent to reach it. The default disables that listener. Deployment values
and network rules belong in
[GitOps](https://github.com/Disease-Prediction-ASET26/disease-prediction-gitops/tree/main/clusters).

The trace exporter uses a bounded asynchronous queue and short timeouts. Export failure must not
block prediction calls. A sampled request can still lose its trace during a collector outage.

## Find a failed request

1. Select the environment and backend in Grafana's **Application Logs and Errors** dashboard.
2. Read the fixed method, route template, response status, and `duration_ms` in the completion log.
3. Open its `trace_id` in Tempo, when present. Follow the backend stages and prediction client span.
4. Check collection health if the trace or linked log is missing. Sampling and collector limits can
   remove data.

For a sampled request, the backend returns the validated trace ID from its server span in
`X-Trace-Id`. It omits this header for unsampled or invalid contexts and never directly echoes a
caller-supplied ID. The frontend can use the header to link an API 5xx browser report to the same
failed request.

## Metrics and stage timings

HTTP request metrics show endpoint latency and status. Their `uri` label uses reviewed route
templates, including requests rejected before Spring MVC selects a handler. Unknown paths use
`UNKNOWN`; raw IDs and query values never become labels.

Assessment traces include fixed operations for patient lookup, assessment persistence, and report
sending. The stage metrics are:

| Metric                                              | Meaning                                                                                                 |
| --------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| `disease_prediction_backend_stage_duration_seconds` | Stage duration histogram.                                                                               |
| `disease_prediction_backend_stage_failures_total`   | Failed stage count. Known 4xx outcomes are excluded; 5xx and unclassified exceptions count as failures. |
| `disease_prediction_client_errors_total`            | Accepted browser reports, labelled only by fixed `kind` and `route_group`.                              |

The stage metrics use only the `stage` label. Its six values are `profile.lookup`,
`persistence.create`, `persistence.read`, `persistence.update`, `persistence.list`, and
`report.send`. Prediction calls have a separate client span, such as `POST /predict` or
`POST /predict/followup`, with a safe route and upstream status. No metric label contains patient or
clinical values.

## What traces contain

Server spans use the HTTP method and an approved `/api/...` route template. Unknown routes get a
generic name. Prediction and identity client calls also use fixed operation names.

| Retained                                                                             | Excluded                                                                                  |
| ------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------- |
| Canonical method, route, status, fixed operations, and validated trace context.      | Raw URLs, query values, SQL, request bodies, tokens, trace state, and unknown attributes. |
| Error exception class and first application class and line, when available.          | Exception messages, full stacks, filesystem paths, and source method text.                |
| A keyed actor pseudonym after successful session and account checks, when available. | Raw subject IDs, email addresses, names, and clinical values.                             |

The exporter reads at most one in-memory exception event to create the safe error fields, then
removes all events before export. Error fields are `exception.type` and `exception.location`.

The servlet request observation owns the server span and extracts its W3C parent context. The
completion filter updates that request span even while a nested operation is active. If there is no
server observation, the filter creates one sampled `SERVER` span from the parent context and ends it
after the response, including asynchronous completion. Spring HTTP metrics and client/internal
tracing stay enabled. The implementation is in
[the observability package](../src/main/java/com/diseaseprediction/observability/).

### Actor correlation

An authenticated request with a canonical UUID subject can carry `enduser.pseudo.id` on its server
span and `actor_id` in its request log. The value is `usr_` followed by a 128-bit HMAC-SHA256
pseudonym. Its separate key is derived from `DATA_ENCRYPTION_KEY`.

Treat this pseudonym as linkable personal data. It changes when the encryption key changes. It is
never a metric label. Anonymous requests omit the actor field rather than emitting an empty value.

## Read request and error logs

| Event                                          | Level and safe details                                                                     |
| ---------------------------------------------- | ------------------------------------------------------------------------------------------ |
| Completed 1xx–4xx request                      | INFO: method, route template, status, and elapsed milliseconds.                            |
| Completed 5xx request                          | ERROR: the same fields, plus fixed `request_exception` or `handled_server_error` category. |
| Captured exception                             | Approved exception class and first application class and line; no message or stack.        |
| Successful report or follow-up lifecycle check | DEBUG. An invariant violation remains WARN.                                                |

Unknown methods become `unknown` and unapproved routes become `/unmatched`. Security rejections use
the same finite route list before MVC mapping. The correlation prefix includes validated trace and
span IDs, plus the actor pseudonym after authentication.

### Browser error reports

Authenticated clients can submit `POST /api/telemetry/client-errors`.

- Required fields are exactly `kind`, `error_type`, and `route_group` from the approved lists.
- An API response error uses `error_type=UNKNOWN` and may add `failed_trace_id`.
- A trace ID must be nonzero, lowercase, and exactly 32 hexadecimal characters.
- Extra fields, unknown values, and trace IDs on other event kinds return an empty 400 response.
- Accepted reports return 204. Their own submission trace is separate from the failed request trace.

The backend logs only the fixed enum values, an available actor pseudonym, and the optional
validated failed-request trace ID. Route groups are `PUBLIC`, `ONBOARDING`, `ACCOUNT`, `PATIENT`,
`DOCTOR`, `ADMIN`, and `UNKNOWN`. The report counter has at most 42 kind/route-group combinations.

Uncaught React errors, browser errors, unhandled rejections, and API response errors log at ERROR.
Errors caught by a React boundary log at WARN. Recoverable React errors log at INFO. Reports never
contain messages, stacks, URLs, bodies, or tokens. See the
[frontend guides](https://github.com/Disease-Prediction-ASET26/disease-prediction-fe/tree/develop/docs)
for browser-side limits.

## Framework log protection

The backend requires Logback and the Java Util Logging (JUL) bridge to SLF4J. Startup rejects custom
JUL configuration files, classes, and log managers. The filter does not change HTTP response
handling.

For Spring Web, Catalina, Coyote, and Tomcat, the filter:

- Drops DEBUG and TRACE records even if the logger is configured more verbosely.
- Replaces request-bearing framework warnings and errors with fixed diagnostics before appenders see
  them.
- Keeps only a reviewed source family, method, route, status, exception class, application location,
  and valid correlation fields. It restores the caller's logging context after replacement.
- Writes expected MVC validation and not-found diagnostics at INFO. Other warnings and errors keep
  their severity.

Tomcat can report a failure after the request trace closes, so its replacement record can lack a
trace ID. Access-audit and bootstrap-invitation failures use the same safe diagnostic fields.

This protection does not cover every application, SQL, authentication, library, or access logger.
Keep request and personal data out of all new log statements. Review interceptors and exception
handlers when they change. Do not enable verbose logging for unreviewed paths.

Use the supported logging setup. A normal Logback reset reinstalls the filter, but can leave a gap;
do not reset or reload it during requests. Do not clear the filter list, modify JDK JUL defaults,
add JUL handlers later, change logger parents, or replace the logging backend. Other containers and
custom logging arrangements have not been tested.

## Check changes

Run the backend's required test command:

```bash
./mvnw clean test
```

The tracing integration test uses separate local prediction and collector stubs. It checks continued
prediction during collector failures, resumed export, and a public MVC route's allowed fields. It
does not exercise authenticated assessment persistence. Use the GitOps guide for a synthetic
end-to-end check in development.
