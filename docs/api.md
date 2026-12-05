# API

Base URL: `http://localhost:8099`

| Endpoint | Purpose | Status |
|---|---|---|
| `POST /api/v1/onboardings` | Start an onboarding for a flow `type` | Working |
| `POST /api/v1/onboardings/next-step` | Get the current next step; also used to poll while a step is `WAIT` | Working; `WAIT` is not produced yet |
| `POST /api/v1/onboardings/steps` | Submit the user input (`userInput`) for the current or an earlier completed step | `USER_INPUT`; a challenge has one option (a flow with more is refused when it loads) |
| `POST /api/v1/onboardings/challenges/initiate` | Initiate the pending challenge | Working |
| `POST /api/v1/onboardings/challenges/confirm` | Confirm it with the user's proof | Working; every answer other than passed is `CHALLENGE_FAILED` |
| `GET /swagger` | The OpenAPI contract | Working |
| `GET /q/health` (`/live`, `/ready`, `/started`) | Health checks; readiness includes the database | Working |
| `GET /q/metrics` | Prometheus metrics | Working |

Requests carry `session` (an encrypted JWT), `stepId` and `userInput`. Successful responses return `session` and `nextStep`. Failures return a separate `{ "error": { "code", "message" } }` body and never contain `nextStep`. The full contract is in [`src/main/resources/META-INF/openapi.yaml`](../src/main/resources/META-INF/openapi.yaml).

| Error | Status | Meaning |
|---|---|---|
| `INVALID_REQUEST` | 400 | Malformed body or missing fields |
| `UNKNOWN_FLOW_TYPE` | 400 | No flow of that type |
| `INVALID_INPUT` | 400 | `userInput` does not match the step schema |
| `CHALLENGE_FAILED` | 400 | The challenge was not passed, or the type is not offered; the app may try again |
| `CHALLENGE_NOT_FOUND` | 404 | The challenge is unknown or was replaced; the app must not retry it |
| `INVALID_SESSION` | 401 | The session is invalid or expired |
| `ONBOARDING_NOT_FOUND` | 404 | The onboarding no longer exists |
| `ONBOARDING_FAILED` | 409 | The onboarding failed for good (an internal call that can never work, or a condition that cannot be evaluated); it never continues |
| `INPUT_TAMPERED` | 403 | A step with tamper protection received values that are not what it sent, or the session did not carry this step's signature |
| `STEP_NOT_ALLOWED` | 409 | The step is neither next nor an earlier one that still counts, or the onboarding has ended |
| `NOT_IMPLEMENTED` | 501 | The step cannot be submitted yet |
| `INTEGRATION_UNAVAILABLE` | 500 | A third party called by a step did not answer well; try again |

A step with tampering protection can be retried with the session the app already holds, for example when a response was lost. Once the app has received the next step, its session no longer carries that step's signature, so resubmitting the protected step answers 403 `INPUT_TAMPERED`.

An onboarding that has ended (`COMPLETED`, `REJECTED` or `FAILED`) accepts no changes: submitting a step and initiating or confirming an unpassed challenge answer 409 `STEP_NOT_ALLOWED`. This also holds for a request that was already being processed when the onboarding ended.

Initiating or confirming a challenge that has already passed answers 200 with the current step, without calling the provider or changing anything, so a lost response can be repeated.

## Known gaps

- Challenge errors are not yet told apart, pass-through is ignored, and a step can offer only one challenge option; a flow with more is refused when it loads (M019).
- A `USER_INPUT` step needs a `schema` or a `challenge`; with only a challenge it asks for nothing.
