# START step and two-phase challenges

**Status:** agreed 2026-11-29, `START` rules revised 2026-11-30. Challenges with one option run on `START` and input steps (M014, M016, M017); see the [tasks](../specs/002-flow-engine-mvp/tasks.md) for what is missing.

## Flow

- Every flow has exactly one `START` step. It is the first step and has no incoming transition.
- `START` may have an input `schema`, an integration, a challenge, several of these, or none.
- A challenge exists only inside a step (`START` or `USER_INPUT`). The `CHALLENGE` step type is removed.
- A `challenge` block lists the options the user can choose from, and one `passThroughOnTechnicalError` setting (default `false`).
- When `START` has both a challenge and an integration, the challenge comes first.

```json
{
  "id": "customer-onboarding",
  "type": "PERSONAL",
  "version": 2,
  "steps": [
    {
      "id": "begin",
      "type": "START",
      "challenge": {
        "options": [{ "type": "CAPTCHA", "provider": "RECAPTCHA_GOOGLE" }]
      }
    },
    {
      "id": "phone",
      "type": "USER_INPUT",
      "schema": {
        "type": "object",
        "properties": { "phone": { "type": "string" } },
        "required": ["phone"]
      },
      "challenge": {
        "options": [
          { "type": "OTP_SMS", "provider": "REST" },
          { "type": "OTP_VOICE", "provider": "REST" }
        ],
        "passThroughOnTechnicalError": false
      }
    },
    { "id": "done", "type": "COMPLETE_ONBOARDING" }
  ],
  "transitions": [
    { "from": "begin", "to": "phone" },
    { "from": "phone", "to": "done" }
  ]
}
```

The `REST` provider is not designed yet, so its call settings are left out.

## API

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/onboardings` | Start |
| `POST /api/v1/onboardings/steps` | Submit step input |
| `POST /api/v1/onboardings/challenges/initiate` | Initiate the chosen challenge |
| `POST /api/v1/onboardings/challenges/confirm` | Confirm it with the user's proof |

Every request after start carries the session. A step that needs a challenge answers with `next: INITIATE`, a `challengeId` and the challenge types. Initiate answers with `next: CONFIRM`. Confirm answers with the next step. The app never sees provider names.

## Sequence: START

Example with a CAPTCHA. Nothing is written to the database until `START` completes.

```mermaid
sequenceDiagram
    participant App
    participant Engine
    participant Provider
    participant DB
    App->>Engine: start (type, additionalAttributes)
    Engine-->>App: session with onboardingId and challengeId, next INITIATE
    App->>Engine: initiate (session, challengeId, challengeType, data)
    Engine->>DB: does the onboarding exist?
    DB-->>Engine: no
    Engine->>Provider: initiate (challengeId)
    Provider-->>Engine: data for the app
    Engine-->>App: session, data, next CONFIRM
    App->>Engine: confirm (session, challengeId, data)
    Engine->>DB: does the onboarding exist?
    DB-->>Engine: no
    Engine->>Provider: confirm (challengeId, proof)
    Provider-->>Engine: PASSED
    Engine->>DB: create onboarding and completed START step
    Engine-->>App: session with onboardingId only, next step
```

## Sequence: an ongoing step

Example with an SMS code.

```mermaid
sequenceDiagram
    participant App
    participant Engine
    participant Provider
    participant DB
    App->>Engine: submit step (session, stepId, userInput)
    Engine->>DB: save input as PENDING with a new challengeId
    Engine-->>App: next INITIATE, challengeId, challengeTypes
    App->>Engine: initiate (session, challengeId, challengeType, data)
    Engine->>DB: is this the pending challenge of this onboarding?
    DB-->>Engine: yes, with the saved input
    Engine->>Provider: initiate (challengeId, saved input, data)
    Provider->>Provider: check the destination and send the code
    Provider-->>Engine: data for the app
    Engine-->>App: next CONFIRM
    App->>Engine: confirm (session, challengeId, data)
    Engine->>DB: is this the pending challenge of this onboarding?
    Engine->>Provider: confirm (challengeId, proof)
    Provider-->>Engine: PASSED
    Engine->>DB: mark the step COMPLETED
    Engine-->>App: next step
```

## Example messages: START

Start:

```json
{ "type": "PERSONAL", "additionalAttributes": { "deviceId": "abc" } }
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": {
    "id": "begin",
    "type": "START",
    "next": "INITIATE",
    "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
    "challengeTypes": ["CAPTCHA"]
  }
}
```

Initiate:

```json
{
  "session": { "jwt": "<encrypted>" },
  "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
  "challengeType": "CAPTCHA",
  "data": {}
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": {
    "id": "begin",
    "type": "START",
    "next": "CONFIRM",
    "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
    "data": { "widget": "RECAPTCHA_GOOGLE", "siteKey": "<site key>", "action": "ONBOARDING" }
  }
}
```

Confirm:

```json
{
  "session": { "jwt": "<encrypted>" },
  "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
  "data": { "token": "<reCAPTCHA token>" }
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": { "id": "phone", "type": "USER_INPUT", "schema": { "type": "object" } }
}
```

## Example messages: ongoing step

Submit:

```json
{
  "session": { "jwt": "<encrypted>" },
  "stepId": "phone",
  "userInput": { "phone": "+37255512345" }
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": {
    "id": "phone",
    "type": "USER_INPUT",
    "next": "INITIATE",
    "challengeId": "b2a7d9f4-8a3c-4f0e-9d0a-51c5f7a1e2b3",
    "challengeTypes": ["OTP_SMS", "OTP_VOICE"]
  }
}
```

Initiate:

```json
{
  "session": { "jwt": "<encrypted>" },
  "challengeId": "b2a7d9f4-8a3c-4f0e-9d0a-51c5f7a1e2b3",
  "challengeType": "OTP_SMS",
  "data": { "phone": "+37255512345" }
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": {
    "id": "phone",
    "type": "USER_INPUT",
    "next": "CONFIRM",
    "challengeId": "b2a7d9f4-8a3c-4f0e-9d0a-51c5f7a1e2b3",
    "data": { "sentTo": "+372 **** 345" }
  }
}
```

Confirm:

```json
{
  "session": { "jwt": "<encrypted>" },
  "challengeId": "b2a7d9f4-8a3c-4f0e-9d0a-51c5f7a1e2b3",
  "data": { "code": "1234" }
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "nextStep": { "id": "done", "type": "COMPLETE_ONBOARDING" }
}
```

## Engine

- Creates the `challengeId`: one per step that needs a challenge, used by every initiate and confirm for it. Resubmitting a step creates a new one.
- Owns the session and the database. Providers touch neither.
- The session is always encrypted (JWE, AES-256-GCM) with its own secret.
- A step stays `PENDING` until its challenge is done. `challenge_id` is stored on its `step_submissions` row. There is no separate challenge table, and failed attempts are not stored.

| Provider answer | Engine | Step status |
|---|---|---|
| `PASSED` | Completes the step | `COMPLETED` |
| `FAILED` | Returns `CHALLENGE_FAILED`, the user retries | `PENDING` |
| `REFUSED` (initiate only) | Returns `CHALLENGE_REFUSED` | `PENDING` |
| `EXHAUSTED` | Returns `CHALLENGE_EXPIRED` and fails the step, the user submits it again | `FAILED` |
| `NOT_FOUND` | Returns `CHALLENGE_EXPIRED` and fails the step, the user submits it again | `FAILED` |
| `ERROR` | Returns `CHALLENGE_UNAVAILABLE` | `PENDING` |
| `ERROR`, pass-through on | Completes the step | `PASSED_THROUGH` |

An `ERROR` at **initiate** with pass-through on also completes the step as `PASSED_THROUGH`, because the user could never reach confirm.

## Ended onboardings

An onboarding that is `COMPLETED` or `REJECTED` accepts no changes, neither to steps nor to challenges. Submit, and initiate or confirm of an unpassed challenge, answer 409 `STEP_NOT_ALLOWED`. Every save first updates the onboarding only while it is `IN_PROGRESS`, in the same transaction as the step; if it is not, nothing is saved. This also covers a confirm that was waiting for the provider when the onboarding ended.

## Repeated calls

Initiate and confirm of a challenge that has already passed, on `START` or a step, answer 200 with the current step and a session for the same onboarding and expiry. The provider is not called, the proof is not looked at and nothing is written, so this also holds for an ended onboarding. Submits are not idempotent: each one adds a submission. Initiating a pending challenge again calls the provider again.

## START rules

- The `onboardingId` is created by the start request and kept in the session before anything is saved.
- Until `START` completes, the flow type and version, `challengeId` and, once supported, its input and start `additionalAttributes` are kept in the session. Other calls answer 404 `ONBOARDING_NOT_FOUND`.
- With no challenge and no input, `START` completes in the start request. With input and no challenge, it completes on submit.
- `EXHAUSTED` or `NOT_FOUND` saves nothing: the app starts again.
- After completion, `START` cannot be resubmitted (409 `STEP_NOT_ALLOWED`).
- If two confirms arrive together and both pass, the onboarding primary key allows one insert; the other gets a 500 and succeeds when repeated.

## Additional attributes

- `additionalAttributes` is a free-form map. The engine passes it to integrations and challenge providers without reading it.
- Each request passes its own attributes to whatever it calls.
- Start attributes are encrypted into the session, so the app cannot change them afterwards. They are saved with the `START` step.
- During `START`, initiate and confirm pass the start attributes and the request's own attributes separately. Only the start set is saved.
- The app chose these values, so integrations must not treat them as verified.

## Errors

| Situation | Status | Code | What the app does |
|---|---|---|---|
| The provider answers `FAILED` | 400 | `CHALLENGE_FAILED` | Tries again |
| The provider answers `EXHAUSTED` or `NOT_FOUND` | 400 | `CHALLENGE_EXPIRED` | Submits the step again, or starts again at `START` |
| The provider answers `REFUSED` at initiate | 400 | `CHALLENGE_REFUSED` | Corrects the data or waits; the step stays pending |
| The provider answers `ERROR` without pass-through | 503 | `CHALLENGE_UNAVAILABLE` | Tries again |
| Unknown or replaced `challengeId` | 404 | `CHALLENGE_NOT_FOUND` | Never retries it; continues with its latest response |
| The onboarding has ended, and the challenge has not passed | 409 | `STEP_NOT_ALLOWED` | Nothing more can change |
| `challengeType` is not one of the step's options | 400 | `INVALID_REQUEST` | |
| Start `additionalAttributes` over 4 KB | 400 | `INVALID_REQUEST` | |

## Limits and response shape

- Start `additionalAttributes` are at most 4 KB.
- The session before `START` completes lives 10 minutes, configurable. Later requests do not extend it.
- `next`, `challengeId`, `challengeTypes` and `data` are inside `nextStep`.

## Not designed yet

- The `REST` provider settings and calls (M007).
