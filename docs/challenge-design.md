# First step and two-phase challenges

**Status:** agreed 2026-11-29; the first-step lifecycle was revised on 2026-12-02 and replaces the `START` step type (ADR-055). Challenges with one option run on the first step and on later steps; see the [tasks](../specs/002-flow-engine-mvp/tasks.md) for what is missing.

## Flow

- A flow has no special first step type. The first step is the one with no incoming transition, and it must be a `USER_INPUT` step: a terminal or `INTERNAL` first step is refused when the flow loads, because start writes nothing and could not record the ending.
- The onboarding does not exist until the first step succeeds. The orchestration, not the step, keeps what the first step needs in the encrypted session until then, so users configure steps only.
- A `challenge` exists only inside a step (`USER_INPUT`). The `CHALLENGE` and `START` step types are removed.
- A `challenge` block lists the options the user can choose from, and a required `passThroughOnTechnicalError` setting, so the operator decides explicitly whether a technical error lets the user through.
- A `USER_INPUT` step needs a `schema` or a `challenge`. With only a challenge it asks for nothing: the app shows a Continue button and submits an empty input.
- When a step has both a challenge and an integration, the challenge comes first.

```json
{
  "id": "customer-onboarding",
  "type": "PERSONAL",
  "version": 2,
  "steps": [
    {
      "id": "welcome",
      "type": "USER_INPUT",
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
    { "from": "welcome", "to": "phone" },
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

Every request carries the session. Start returns the first step and creates nothing. A step that needs a challenge answers with `next: INITIATE`, a `challengeId` and the challenge types. Initiate answers with `next: CONFIRM`. Confirm answers with the next step. The app never sees provider names.

## Sequence: the first step

Example with a CAPTCHA on the first step. Nothing is written to the database until it succeeds.

```mermaid
sequenceDiagram
    participant App
    participant Engine
    participant Provider
    participant DB
    App->>Engine: start onboarding (type)
    Engine-->>App: session with onboardingId, the first step
    App->>Engine: submit (session, stepId, userInput)
    Engine->>Engine: validate, keep the input and a new challengeId in the session
    Engine-->>App: new session, next INITIATE, challengeId
    App->>Engine: initiate (session, challengeId, challengeType, data)
    Engine->>DB: has this challenge already passed?
    DB-->>Engine: no
    Engine->>Provider: initiate (challengeId)
    Provider-->>Engine: data for the app
    Engine-->>App: session, data, next CONFIRM
    App->>Engine: confirm (session, challengeId, data)
    Engine->>DB: has this challenge already passed?
    DB-->>Engine: no
    Engine->>Provider: confirm (challengeId, proof)
    Provider-->>Engine: PASSED
    Engine->>DB: create onboarding and the completed first step
    Engine-->>App: session with onboardingId only, next step
```

Without a challenge, submitting the first step creates the onboarding at once.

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
    Engine->>DB: has this challenge already passed?
    DB-->>Engine: no
    Engine->>DB: is this the pending challenge of this onboarding?
    DB-->>Engine: yes, with the saved input
    Engine->>Provider: initiate (challengeId, saved input, data)
    Provider->>Provider: check the destination and send the code
    Provider-->>Engine: data for the app
    Engine-->>App: next CONFIRM
    App->>Engine: confirm (session, challengeId, data)
    Engine->>DB: has this challenge already passed?
    DB-->>Engine: no
    Engine->>DB: is this the pending challenge of this onboarding?
    Engine->>Provider: confirm (challengeId, proof)
    Provider-->>Engine: PASSED
    Engine->>DB: mark the step COMPLETED
    Engine-->>App: next step
```

## One step, several actions

A challenge does not add steps. The step keeps its `id` and `type`; the `action` changes. The `action.schema` of a response describes the data the app sends in its next request, so it is not the schema of the step definition in the flow file (that one validates the submitted `userInput` on the server).

| Moment | `step` | `action` |
|---|---|---|
| The form | `phone`, `USER_INPUT` | `SUBMIT_INPUT` with the form's `schema` |
| The form was submitted | `phone`, `USER_INPUT` | `INITIATE_CHALLENGE` with `challengeId`, `challengeTypes`; no schema |
| The challenge was initiated | `phone`, `USER_INPUT` | `CONFIRM_CHALLENGE` with `challengeId`, provider `data`, and the proof `schema` when configured |
| The proof passed | the next step | its own action |

A step has two static payloads in the flow file:

- `payload`: sent with every action of the step.
- `inputPayload`: added only while the action is `SUBMIT_INPUT`. If both define a field, `payload` wins. Only a `USER_INPUT` step can have it.
- Fields an integration maps into the payload follow `payload`: they are sent with every action.

A task for the app to run once, such as starting an SDK, goes in `inputPayload`. The task for the next phase goes in the provider data, for example a constant in the initiate rule's `map`, so it arrives as `action.data` with `CONFIRM_CHALLENGE`:

```json
{
  "id": "identity-verification",
  "type": "USER_INPUT",
  "inputPayload": { "clientTask": "INITIALIZE_IDENTITY_SDK" },
  "challenge": { "options": [ { "type": "KYC_IDENTITY", "provider": "REST",
    "initiate": { "dataContract": { "response": [ { "status": [200], "map": {
      "sdkToken": { "from": "body", "path": "$.sdkToken" },
      "clientTask": "CAPTURE_SELFIE" } } ] } } } ] }
}
```

Initiate has no schema because the phone number was already submitted. The optional `data` of an initiate request is accepted but ignored today: it is not validated and not sent to the provider.

An option can configure `confirmSchema`, a full JSON Schema of the proof:

```json
{ "type": "OTP_SMS", "provider": "REST", "confirmSchema": { "type": "object", "required": ["code"], "properties": { "code": { "type": "string" } } } }
```

- It is shown as `action.schema` of `CONFIRM_CHALLENGE`, and nothing is inferred from the challenge type or from provider placeholders when it is missing.
- A proof that does not match it answers 400 `INVALID_INPUT` before the provider is called: no provider try is spent and the step stays pending.
- A well-formed proof that the provider does not pass answers 400 `CHALLENGE_FAILED`.
- A flow without `confirmSchema` loads as before and enforces no proof shape.

## Example messages: the first step

The first step of the example flow is `welcome`: it asks for nothing and has a CAPTCHA challenge.

Start:

```json
{ "type": "PERSONAL" }
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "step": { "id": "welcome", "type": "USER_INPUT" },
  "action": { "type": "SUBMIT_INPUT" }
}
```

Submit, which keeps the input (here empty) in the session and asks for the challenge:

```json
{
  "session": { "jwt": "<encrypted>" },
  "stepId": "welcome",
  "userInput": {}
}
```

```json
{
  "session": { "jwt": "<encrypted, holds the input>" },
  "step": { "id": "welcome", "type": "USER_INPUT" },
  "action": {
    "type": "INITIATE_CHALLENGE",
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
  "challengeType": "CAPTCHA"
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "step": { "id": "welcome", "type": "USER_INPUT" },
  "action": {
    "type": "CONFIRM_CHALLENGE",
    "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
    "data": { "widget": "RECAPTCHA_GOOGLE", "siteKey": "<site key>", "action": "ONBOARDING" }
  }
}
```

Confirm, which creates the onboarding:

```json
{
  "session": { "jwt": "<encrypted>" },
  "challengeId": "6f1c0c1e-3a0e-4a53-9a57-0d7b2f2f6a10",
  "data": { "token": "<reCAPTCHA token>" }
}
```

```json
{
  "session": { "jwt": "<encrypted, onboardingId only>" },
  "step": { "id": "phone", "type": "USER_INPUT" },
  "action": { "type": "SUBMIT_INPUT", "schema": { "type": "object" } }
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
  "step": { "id": "phone", "type": "USER_INPUT" },
  "action": {
    "type": "INITIATE_CHALLENGE",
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
  "challengeType": "OTP_SMS"
}
```

```json
{
  "session": { "jwt": "<encrypted>" },
  "step": { "id": "phone", "type": "USER_INPUT" },
  "action": {
    "type": "CONFIRM_CHALLENGE",
    "challengeId": "b2a7d9f4-8a3c-4f0e-9d0a-51c5f7a1e2b3",
    "data": { "sentTo": "+372 **** 345" },
    "schema": { "type": "object", "required": ["code"], "properties": { "code": { "type": "string" } } }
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
  "step": { "id": "done", "type": "COMPLETE_ONBOARDING" },
  "action": { "type": "NONE" }
}
```

A proof that does not match the `confirmSchema`:

```json
{ "error": { "code": "INVALID_INPUT", "message": "The input is not valid." } }
```

## Resume

`POST /next-step` while a challenge waits:

- **A later step:** the engine finds the step's `PENDING` row and returns the same step with `INITIATE_CHALLENGE` and the saved `challengeId`.
- **The first step:** the engine reads the `challengeId` held in the session and returns the same.
- **Never:** a provider call, a new `challengeId`, a saved row or a completed step. Fetching a step never sends a message.
- **Limit:** the engine does not save that the challenge was initiated, nor the provider's answer. After a lost initiate response it cannot rebuild `CONFIRM_CHALLENGE`; it shows `INITIATE_CHALLENGE`, which does not say whether a message was already sent. This is not fixed here, because it needs a saved phase or provider answer.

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
| `ERROR` | Returns 500 `CHALLENGE_UNAVAILABLE` | `PENDING` |
| `ERROR`, pass-through on | Completes the step | `PASSED_THROUGH` |

An `ERROR` at **initiate** with pass-through on also completes the step as `PASSED_THROUGH`, because the user could never reach confirm.

## Ended onboardings

An onboarding that is `COMPLETED` or `REJECTED` accepts no changes, neither to steps nor to challenges. Submit, and initiate or confirm of an unpassed challenge, answer 409 `STEP_NOT_ALLOWED`. Every save first updates the onboarding only while it is `IN_PROGRESS`, in the same transaction as the step; if it is not, nothing is saved. This also covers a confirm that was waiting for the provider when the onboarding ended.

## Repeated calls

Initiate and confirm of a challenge that has already passed, on the first step or a later one, answer 200 with the current step and a session for the same onboarding and expiry. The provider is not called, the proof is not looked at and nothing is written, so this also holds for an ended onboarding. Submits are not idempotent: each one adds a submission. Initiating a pending challenge again calls the provider again.

## First step rules

- The `onboardingId` is created by the start request and kept in the session before anything is saved.
- Until the first step succeeds, the session holds the flow type and version and, after a submit with a challenge, the `challengeId` and the validated input (at most 4 KB, else 400 `INVALID_REQUEST`). It lives 10 minutes and later requests do not extend it.
- Next step before then answers the first step again from the session alone.
- Submitting the first step again replaces the waiting input and creates a new `challengeId`.
- Without a challenge, submitting the first step creates the onboarding in the same transaction as its row.
- `EXHAUSTED` or `NOT_FOUND` saves nothing: the app starts again.
- Once the onboarding exists, the first step is an ordinary step: submitting it again is a resubmission. A challenge of the first step that was replaced by another submit and never passed answers 404 `CHALLENGE_NOT_FOUND`, without calling the provider.
- If two confirms arrive together and both pass, the onboarding primary key allows one insert; the other gets a 500 and succeeds when repeated.
- Any other step submitted before the onboarding exists answers 409 `STEP_NOT_ALLOWED`.

## Errors

| Situation | Status | Code | What the app does |
|---|---|---|---|
| The provider answers `FAILED` | 400 | `CHALLENGE_FAILED` | Tries again |
| The provider answers `EXHAUSTED` or `NOT_FOUND` | 400 | `CHALLENGE_EXPIRED` | Submits the step again, or starts again |
| The provider answers `REFUSED` at initiate | 400 | `CHALLENGE_REFUSED` | Corrects the data or waits; the step stays pending |
| The provider answers `ERROR` without pass-through | 500 | `CHALLENGE_UNAVAILABLE` | Tries again |
| Unknown or replaced `challengeId` | 404 | `CHALLENGE_NOT_FOUND` | Never retries it; continues with its latest response |
| The onboarding has ended, and the challenge has not passed | 409 | `STEP_NOT_ALLOWED` | Nothing more can change |
| `challengeType` is not one of the step's options | 400 | `INVALID_REQUEST` | |

## Limits and response shape

- The session before the first step succeeds lives 10 minutes, configurable. Later requests do not extend it.
- `type`, `challengeId`, `challengeTypes`, `data` and `schema` are inside `action`; `step` keeps the step's `id` and `type`.

## Not designed yet

- The `REST` provider settings and calls (M007).
