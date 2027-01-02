# Authentication and data access

Run commands from this repository root unless a step gives another directory.

## Authentication (Hanko)

Every `/api/**` request needs a Hanko session token in `Authorization: Bearer <token>` (MDD
Iteration 6). Without one the API answers 401. The backend:

1. checks the token offline: RS256 signature against Hanko's JWKS, expiry, issuer and audience;
2. asks Hanko (`POST /sessions/validate`) whether the session is still active, so logout and
   revocation work before the token expires. The answer is reused for 60 seconds per session. An
   uncached request is refused with 503 if Hanko cannot be reached. A cached active result remains
   usable until its cache expiry;
3. loads the user by the token's `sub` claim (`users.identity_id`) and uses the role stored in this
   database. Roles never come from the token or the request.

The token must contain a verified primary email before the user can create or access a profile,
change consent or submit an assessment. If the email is missing or unverified, the API responds with
`email-not-verified`: 400 for onboarding and 403 for existing profile operations. Verify the email
in Hanko and obtain a new session token before retrying. This also applies to accounts created
during the development demo; their data is not deleted. The backend checks the claim in the token,
not the current email state in Hanko. A previously issued token may contain stale claims until it
expires or its session is revoked.

An environment can quarantine known unsafe Hanko user IDs. A quarantined subject gets 403
`account-quarantined` for application API requests, even if the email claim is verified. This does
not disable the account or remove its Hanko credentials. Verification alone does not make
credentials enrolled during an unsafe registration period trustworthy.

To enable quarantine, set `HANKO_QUARANTINE_ENABLED=true` and set `HANKO_QUARANTINE_FILE` to a
mounted secret file containing one canonical Hanko public user UUID per line. The backend fails to
start if the file is missing, empty, malformed or over 128 KiB. The file is read at startup; restart
all backend replicas after changing it. Protect the subject list and keep it out of Git and logs.
Leave quarantine disabled in environments that do not need it. Recovery requires a separately
verified identity and an operator-reviewed data migration; do not simply remove an old subject after
email verification.

On the first verified login there is no profile yet: `GET /api/me` returns 404, then `POST /api/me`
creates the patient profile and records consent. `POST /api/assessments` needs a patient with an
active consent.

Assessments are stored (MDD Iteration 7): the input, the follow-up state and the latest result are
kept encrypted in `assessments`, each with a `DRAFT` report in `reports`. The follow-up loop sends
`assessmentId` and the answer to `POST /api/assessments/followup`; the server keeps the symptom
sets. `GET /api/assessments` lists the patient's assessments and `GET /api/assessments/{id}` opens
one. Reading needs a verified email but no active consent, and only the owner can open an
assessment: another patient's id and an unknown id both get 404 `assessment-not-found`. Errors are
`application/problem+json` with a `code` such as `profile-required` or `consent-required`.

### Local Hanko

`docker compose up -d` also starts a local Hanko (v3.2.2), its
own database, and [Mailpit](https://mailpit.axllent.org/), which catches the passcode emails. Set
`HANKO_SECRETS_KEY` in `.env` first (`openssl rand -base64 32`).

| Service                   | URL                   |
| ------------------------- | --------------------- |
| Hanko public API          | http://localhost:8100 |
| Mailpit (passcode emails) | http://localhost:8025 |

The backend defaults match this local Hanko (issuer `http://localhost:8100`, audience
`pocket-doc-local`), so `./mvnw spring-boot:run` needs no extra settings. Signup is enabled,
passkeys work for `http://localhost:5173`, and Google login is not configured locally.
`docker compose down -v` deletes all local Hanko users. The configuration is in
`local/hanko/config.yaml`. Keep `HANKO_SECRETS_KEY` safe with the Hanko database backup.

Do not change `HANKO_SECRETS_KEY` without planning a key migration; Hanko cannot decrypt existing
signing keys with a different key.

To use another Hanko instance, set these variables. Deployment values are maintained in the
[GitOps operations guides](https://github.com/Disease-Prediction-ASET26/disease-prediction-gitops/tree/main/docs).

| Variable                  | Local default                                 |
| ------------------------- | --------------------------------------------- |
| `HANKO_ISSUER`            | `http://localhost:8100`                       |
| `HANKO_JWKS_URI`          | `http://localhost:8100/.well-known/jwks.json` |
| `HANKO_AUDIENCE`          | `pocket-doc-local`                            |
| `HANKO_API_URL`           | `http://localhost:8100`                       |
| `HANKO_SESSION_CHECK_TTL` | `60s`                                         |

### Personal Data Access Guard (AOP)

Three annotations in `security/access` guard service methods that touch personal or health data:

- `@RequiresActiveConsent`: `ConsentAspect` runs `ProfileService.requireConsentingPatient()` before
  the method, so only a patient with a verified email and an active consent gets in (403
  `consent-required` otherwise). Use it instead of calling the check in the method body.
- `@AuditedAccess(action = ..., resource = ...)`: `AccessAuditAspect` writes one row per call to
  `access_audit_events` with the outcome `ALLOWED`, `DENIED` (any 401/403) or `FAILED`, and a reason
  code. Rows hold the user id and role only. The table is append-only: triggers reject `UPDATE`,
  `DELETE` and `TRUNCATE`.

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

The order is audit, consent, ownership, so the audit records the refusals of the other two. Spring
AOP only sees calls from outside the bean. Requests refused earlier by the security filter chain are
not audited. To look at the local audit trail:

```bash
docker exec -it disease-prediction-postgres psql -U disease_prediction -d disease_prediction \
  -c "SELECT occurred_at, actor_role, action, resource_type, outcome, reason_code FROM access_audit_events ORDER BY occurred_at;"
```

For the lab explanation, see
[MDD iteration 6](https://github.com/Disease-Prediction-ASET26/disease-prediction-docs/tree/main/organizatorial/mdd/iteration6).
