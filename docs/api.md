# Backend API and prediction boundary

Run commands from this repository root unless a step gives another directory.

## Prediction service

`POST /api/assessments` calls the Python service at `PREDICTION_SERVICE_BASE_URL` (default
`http://localhost:8000`) using `POST /predict`. The backend combines free text with checklist
symptoms and their severity and duration, then maps the AI response to the frontend API contract. It
requests the top five results. Requests allow up to 2,048 free-text characters, 50 symptom entries,
and 64 characters per entry. The AI service rejects descriptions that exceed its 512-token model
window instead of analysing only a truncated prefix. The HTTP client uses a 2-second connect timeout
and a 90-second response timeout.

Red-flag assessments return immediately with `emergencyDetected: true` and no prediction result. If
the service cannot recognise any symptom, the backend returns 422. Network failures return 503;
other prediction-service errors return 502. Set `PREDICTION_SERVICE_BASE_URL=http://ai:8000` in
Kubernetes or use the matching service name in the Docker Compose profile.

## API contracts

The [OpenAPI folder](../src/main/resources/openapi/) defines assessment, profile, doctor,
administrator, appointment, and client telemetry APIs. The contracts are the source for generated
interfaces and data transfer objects. Use [the development guide](development.md) to change a
contract.

The [service layer](../src/main/java/com/diseaseprediction/service/) owns validation, access rules,
report routing, and appointment booking. Controllers implement generated interfaces and delegate to
these services.

## Appointments

Doctors publish individual slots or a whole day's slots. Patients search availability by month and
book a slot. The service checks consent, account status, and doctor eligibility. Database
constraints and transaction retries handle concurrent booking attempts. Either participant can
cancel an appointment.

Use the appointment contract and [database migrations](../src/main/resources/db/migration/) for
exact fields and constraints. The integration suites in [tests](../src/test/) cover booking,
cancellation, and batch publication.

## Administrator access audit

Administrators can list and filter access events with `GET /api/admin/audit-events`. The resource
types include availability slots and appointments as well as profiles, assessments, reports, and
account administration. Reading the audit is recorded as an access event too.
