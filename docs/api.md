# API

Base URL: `http://localhost:8099`

| Endpoint | Purpose | Status |
|---|---|---|
| `POST /api/v1/onboardings` | Start an onboarding for a flow `type` | Working |
| `POST /api/v1/onboardings/next-step` | Get the current step and action again (resume) | Working; `WAIT` is not produced yet |
| `POST /api/v1/onboardings/steps` | Submit the user input (`userInput`) for the current or an earlier completed step | `USER_INPUT`; a challenge has one option (a flow with more is refused when it loads) |
| `POST /api/v1/onboardings/challenges/initiate` | Initiate the pending challenge | Working; the optional request `data` is ignored for now |
| `POST /api/v1/onboardings/challenges/confirm` | Confirm it with the user's proof | Working; a proof that does not match a configured `confirmSchema` is `INVALID_INPUT`; every other answer than passed is `CHALLENGE_FAILED` |
| `GET /swagger` | The OpenAPI contract | Working |
| `GET /q/health` (`/live`, `/ready`, `/started`) | Health checks; readiness includes the database | Working |
| `GET /q/metrics` | Prometheus metrics | Working |

Requests carry `session` (an encrypted JWT), `stepId` and `userInput`. Successful responses return `session`, `step` and `action`. Failures return a separate `{ "error": { "code", "message" } }` body and never contain `step` or `action`. The full contract is in [`src/main/resources/META-INF/openapi.yaml`](../src/main/resources/META-INF/openapi.yaml).

## The response: a step and an action

A **step** says where the customer is in the flow. An **action** says what the app does next within that step. The step keeps its `id` and `type` while a challenge runs, so the app never has to guess from missing fields.

```json
{
  "session": { "jwt": "<current encrypted session>" },
  "step": { "id": "terms", "type": "USER_INPUT", "payload": { "text": "Terms and conditions..." } },
  "action": {
    "type": "SUBMIT_INPUT",
    "schema": { "type": "object", "required": ["accepted"], "properties": { "accepted": { "type": "boolean" } } }
  }
}
```

- `step`: `id`, `type` (`USER_INPUT`, `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`) and an optional `payload`. It never has a `schema`.
- `step.payload` comes with every action of the step, except the fields a flow lists in the step's `inputPayload`: those are sent only while `action.type` is `SUBMIT_INPUT`, so a task for the app to run once is not repeated during a challenge.
- `action.type` says which endpoint the app calls next. The app does not send `action.type` back.

| `action.type` | The app | Other action fields |
|---|---|---|
| `SUBMIT_INPUT` | Collects the input and calls `POST /steps` | `schema`: the step's input JSON Schema; absent when the step asks for nothing |
| `INITIATE_CHALLENGE` | Calls `POST /challenges/initiate` | `challengeId`, `challengeTypes` |
| `CONFIRM_CHALLENGE` | Collects the proof and calls `POST /challenges/confirm` | `challengeId`, `data` (from the provider, for example an expiry), `schema` of the proof when the flow configures a `confirmSchema` |
| `NONE` | Nothing more with this API: the step is `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING` | none |

- `action.schema` describes only what the app sends next: `userInput` for `SUBMIT_INPUT`, the proof `data` for `CONFIRM_CHALLENGE`. It never describes `session`, `stepId`, `challengeId` or `challengeType`. `INITIATE_CHALLENGE` has no schema: the phone number was already submitted.
- `action.data` is output of the provider for the app's screen. It is not a schema.
- The step definition's `schema` in the flow file is the server-side check of `userInput`. It is unchanged; only the response moved it to `action.schema`.
- Fields that do not apply are absent, never `null`.

A challenge step is one business step. Submitting its input returns the same step with `INITIATE_CHALLENGE`, initiating returns it with `CONFIRM_CHALLENGE`, and a passed confirmation returns the next step directly. Nothing says "phone completed" in between.

### Migrating from `nextStep`

This is a breaking change: the response has no `nextStep` any more, and both shapes are not sent side by side.

| Before | Now |
|---|---|
| `nextStep.id`, `nextStep.type` | `step.id`, `step.type` |
| `nextStep.payload` | `step.payload` |
| `nextStep.schema` | `action.schema` (with `action.type = SUBMIT_INPUT`) |
| `nextStep.next = INITIATE` or `CONFIRM` | `action.type = INITIATE_CHALLENGE` or `CONFIRM_CHALLENGE` |
| `nextStep.challengeId`, `challengeTypes`, `data` | `action.challengeId`, `challengeTypes`, `data` |
| `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING` as `nextStep` | the same `step`, with `action.type = NONE` |

### Resuming

`POST /next-step` answers from what the engine holds. A challenge that was submitted but not passed comes back as the same step with `INITIATE_CHALLENGE` and the same `challengeId`, for a later step (from the `PENDING` row) and for the first step (from the session). Resuming never calls the provider, never sends a message and never creates a new `challengeId`.

**Known limit:** the engine does not save that a challenge was initiated, nor the provider's answer. After a lost initiate response a resume shows `INITIATE_CHALLENGE` again, even though a message may already have been sent. It cannot rebuild `CONFIRM_CHALLENGE`. The app can initiate again or confirm with the code it already has; the provider decides what is still valid.

| Error | Status | Meaning |
|---|---|---|
| `INVALID_REQUEST` | 400 | Malformed body or missing fields |
| `UNKNOWN_FLOW_TYPE` | 400 | No flow of that type |
| `INVALID_INPUT` | 400 | `userInput` does not match the step schema, or a confirm proof does not match the option's `confirmSchema` (the provider is not called) |
| `CHALLENGE_FAILED` | 400 | The proof was well formed but the provider did not pass it, or the type is not offered; the app may try again |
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
- The optional `data` of an initiate request is accepted but not used: it is neither validated nor sent to the provider. A schema for initiate data is not offered until that changes.
