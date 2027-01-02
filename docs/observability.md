# Backend metrics, traces, and logs

Run commands from this repository root unless a step gives another directory.

## Request telemetry

The application can expose Prometheus metrics on a separate management port. Set `MANAGEMENT_PORT`
to a private, nonzero port different from the application port and allow only the monitoring agent
to reach it. The default `-1` disables the listener. Only `GET /actuator/prometheus` is exposed
without authentication, and only on that distinct port.

Set `TRACING_ENABLED=true` to export sampled OpenTelemetry traces. Set `TRACING_ENDPOINT` to the
private collector's complete `/v1/traces` URL and `TRACING_SAMPLE_RATE` between `0` and `1` (default
`0.1`). The exporter uses a bounded asynchronous queue. It validates the framework's HTTP method,
route and status tags, then exports only canonical HTTP attributes and reviewed API route templates.
Known prediction and identity client calls use fixed operation names. Prediction client spans
include the HTTP method when present, for example `POST /predict` and `POST /predict/followup`.
Server span names include the method when available and one of the reviewed `/api/...` route
templates. A server-request-only tracing handler owns Spring's servlet observation span and extracts
its W3C parent. The request completion filter annotates that span through the request observation
context, so it does not depend on whichever nested span is current. Spring's HTTP metrics and the
existing client and internal tracing handlers remain enabled. If no server observation exists, the
filter creates one sampled `SERVER` span using only the W3C parent context and ends it after the
response, including async completion. Both paths stamp validated method, route template, response
status, and actor pseudonym. When method metadata is absent, an exact reviewed route or path
template is used alone. URLs, query strings, SQL, exception messages, stacks, trace state, and
unknown attributes are removed. Error spans may retain the exception's simple class name as
`exception.type` and the first application class and line as `exception.location`. The exporter
extracts these from at most one in-memory exception event, then removes all events before export. It
never exports the exception message, full stack, source file path, or method text. Unknown routes
keep a generic span name. Sampled requests return the validated trace ID from that server span in
the `X-Trace-Id` response header. The header is omitted for unsampled or invalid contexts; the
backend does not echo a caller-supplied trace ID directly. After Hanko session validation and the
account-status check, authenticated requests with a canonical UUID subject may include
`enduser.pseudo.id` on the server span and in request-scoped log correlation. It is `usr_` plus a
128-bit HMAC-SHA256 pseudonym, using a domain-separated key derived from `DATA_ENCRYPTION_KEY`. The
raw subject, email, and token are not exported or logged. The pseudonym is not added to metrics and
changes if `DATA_ENCRYPTION_KEY` changes. Keep request bodies and personal data out of logs and any
new instrumentation. The console log correlation pattern renders trace and span IDs so Grafana can
link sampled request logs to a trace. It includes a validated `actor_id` only for authenticated
requests, using a keyed pseudonym; anonymous requests do not emit an empty or redacted actor field.
Unsampled traces may not be retained. Each completed HTTP request logs only its allowlisted method
and route template, numeric response status, and elapsed milliseconds. If Spring Security rejects a
request before MVC selects a handler, the filter matches its path only against the same finite route
templates and never logs path values. Unknown methods are logged as `unknown`; unapproved routes use
`/unmatched`. A validated actor pseudonym appears as `actor_id` in the correlation prefix after
authentication. Expected 4xx responses log at INFO; 5xx responses log at ERROR. A 5xx with a
captured exception adds its bounded exception class and first application class and line with the
fixed category `request_exception`; a 5xx without one uses `handled_server_error`. These logs never
include exception messages, stacks, filesystem paths, request URLs, query strings, headers, or
bodies. Successful report and follow-up lifecycle checks log at DEBUG; invariant violations remain
WARN.

Assessment traces add fixed spans for patient lookup, assessment persistence, and report sending.
The `disease_prediction_backend_stage_duration` histogram and
`disease_prediction_backend_stage_failures_total` counter use the same six fixed stage names; their
only label is `stage`. Recognized 4xx outcomes are not stage failures; 5xx and unclassified
exceptions are. The AI call has its own client span with its safe route and upstream status, while
the HTTP request metric remains the per-endpoint latency view. No patient or clinical values are
stage attributes or metric labels. HTTP server metrics use the same reviewed route templates for
their `uri` label, including requests that security rejects before MVC mapping. Unapproved paths use
`UNKNOWN` and never add request path values to metric labels.

Authenticated clients may report `POST /api/telemetry/client-errors`. Existing reports use exactly
`kind`, `error_type`, and `route_group`. API response errors use those fields plus an optional
`failed_trace_id`, which must be a nonzero, lowercase 32-character trace ID when present and is
omitted when the failed response had no valid one; their `error_type` is `UNKNOWN`. Other extra
fields, misplaced trace IDs, and unknown values receive an empty 400 response. Accepted reports
return 204. The backend logs only the fixed enum values, a validated actor pseudonym when available,
and the API error's validated `failed_trace_id` when sent. This ID links the browser report to the
failed request log; the telemetry submission has its own trace. Uncaught React errors, browser
errors, unhandled rejections, and API response errors log at ERROR; errors caught by a React
boundary log at WARN; recoverable React errors log at INFO. The
`disease_prediction_client_errors_total` counter uses only the `kind` and `route_group` labels, with
at most 42 combinations. Route groups are `PUBLIC`, `ONBOARDING`, `ACCOUNT`, `PATIENT`, `DOCTOR`,
`ADMIN`, and `UNKNOWN`. It does not record messages, stacks, URLs, request bodies, or tokens.

The backend requires Logback for request-log protection. It suppresses DEBUG and TRACE records in
Spring Web, Catalina, Coyote, and Tomcat, even if a logger is set to a more verbose level. Selected
embedded Tomcat failure records and Spring MVC's default exception-resolver records are replaced
with a fixed diagnostic. When available, that diagnostic includes a bounded logger family, canonical
method, route and status, plus the exception type and first safe application class and line. It
copies only valid current trace/span IDs and a validated actor pseudonym into the replacement
record, then restores the caller's logging context. Tomcat may log a failure after the request trace
has closed, so that replacement may have no trace ID. The original message, exception, and causes
are discarded. Access-audit and bootstrap-invitation failures use the same safe details.

This protection sanitizes Tomcat/container and Spring Web `WARN`/`ERROR` records, along with fixed
request-bearing resolver categories, before appenders see them. Expected MVC 4xx validation and
not-found records are written at INFO; request completion already records the canonical route,
status, and duration. Other framework warnings and all errors keep their severity. It drops
`TRACE`/`DEBUG` records from those framework packages. It does not cover all application, library,
SQL, authentication, or access logs. Do not log request data in those paths or enable verbose
logging for them. Review logging when adding interceptors or changing exception handling. The
application checks at startup that Logback is active and Java Util Logging (JUL) routes through the
SLF4J bridge. It rejects custom JUL configuration files, configuration classes, and log managers.
Modifying the JDK's default JUL configuration, adding handlers later, changing logger parents, or
replacing the logging backend is unsupported. A normal Logback context reset reinstalls the filter,
but there can be a gap during the reset; do not reset or reload logging while requests are active.
Directly clearing the filter list is unsupported. Other server containers and nonstandard logging
configurations have not been tested. The filter does not change HTTP response handling.

The tracing integration test uses separate local prediction and collector stubs to check that the
prediction client continues during collector failures and that new exports resume. It also checks a
public MVC request against the reviewed route allowlist. It does not exercise authenticated
assessment persistence.
