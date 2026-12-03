# Onboarding API — contract notes

The authoritative contract is [`openapi.yaml`](../../../src/main/resources/META-INF/openapi.yaml). This page explains the agreed behavior and marks what is not implemented yet. Challenge calls, messages and errors are in the [challenge design](../../../docs/challenge-design.md).

## Endpoints

| Endpoint | Purpose |
|---|---|
| `POST /api/v1/onboardings` | Start an onboarding for a flow `type` |
| `POST /api/v1/onboardings/next-step` | Get the current next step; also used to poll while a step is `WAIT` |
| `POST /api/v1/onboardings/steps` | Submit the current or an earlier completed step |
| `POST /api/v1/onboardings/challenges/initiate` | Initiate the pending challenge |
| `POST /api/v1/onboardings/challenges/confirm` | Confirm it with a proof |

## Start

The client supplies a flow `type`; the server resolves the configured flow and answers with its first step and a session, creating nothing. The onboarding is created when the first step succeeds, after its challenge if it has one.

## Request: submit a step

```json
{
  "stepId": "phone",
  "session": { "jwt": "eyJ..." },
  "userInput": { "phone": "+31600000000" },
  "additionalAttributes": { "campaign": "spring" }
}
```

- `session` is authoritative; never trust other client-provided session identifiers.
- `userInput` is a JSON **object** that must validate against the **complete JSON Schema** returned for that step.
- `additionalAttributes` is free-form data for configured integrations and challenge providers, passed through unread. It is untrusted and must not replace server-trusted values. Not passed on yet (M018).

## Response: next user action

```json
{
  "session": { "jwt": "eyJ..." },
  "nextStep": {
    "id": "address",
    "type": "USER_INPUT",
    "schema": {
      "type": "object",
      "properties": { "street": { "type": "string" }, "city": { "type": "string" } },
      "required": ["street", "city"]
    }
  }
}
```

`nextStep.schema` is the complete schema, not a field list or reference. The engine validates against the same version. Only selected integration outputs may be returned in `additionalAttributes`.

## Waiting (not implemented)

```json
{
  "session": { "jwt": "eyJ..." },
  "nextStep": { "type": "WAIT", "retryAfterSeconds": 3 }
}
```

The app polls the next-step endpoint; `retryAfterSeconds` is optional advice. `WAIT` is a response, **not** a step type.

## End of the journey

```json
{
  "session": { "jwt": "eyJ..." },
  "nextStep": {
    "id": "onboarding-completed",
    "type": "COMPLETE_ONBOARDING",
    "payload": { "call": { "method": "GET", "url": "/api/v1/home" } }
  }
}
```

The ending is a terminal step, `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`, returned as HTTP 200 with a flow-defined `payload`. Its documented fields are `message` (text to show), `call` (`method` and `url` the app makes next) and `accessCode` (what the app exchanges for a token); a third party can fill them, see [integrations](../../../docs/integrations.md). Business rejection is not an error.

## Errors

Failures return a separate body with no `nextStep`:

```json
{ "error": { "code": "INVALID_SESSION", "message": "The session is not valid." } }
```

Current codes are listed in the [README](../../../README.md#endpoints), planned challenge codes in the [challenge design](../../../docs/challenge-design.md). Error details must not expose sensitive internal decisions.

## Internal integration mappings (not sent to the app)

Implemented for terminal steps only; see [integrations](../../../docs/integrations.md).

The **flow JSON** declares which REST endpoint or async REST connector a step invokes, which allowlisted fields of the input, stored data, session context and additional attributes are forwarded, and how outputs are used: `integration: { type: "sync-rest" | "async-rest", mapping, connectivity }`. A step may have none. Never blindly forward request headers, secrets or provider payloads. Not implemented yet.

## Correlation

- `onboardingId` comes from the verified session only.
- Every outbound sync and async connector request carries it in the `X-Onboarding-ID` header (planned with the connectors).

## Session resume and lifetime

- An invalid or expired session answers 401 `INVALID_SESSION`, a missing onboarding 404 `ONBOARDING_NOT_FOUND`; nothing is silently recreated.
- An ended onboarding (`COMPLETED` or `REJECTED`) accepts no step or challenge changes: 409 `STEP_NOT_ALLOWED`.
- Initiate and confirm of a passed challenge answer 200 with the current step.
- Successful responses return a session. Its lifetime is one hour by default; extending it when a step completes is not implemented yet (M010). Expiry is not duplicated as a response field.

## Async REST connector (conceptual)

1. A configured REST start call initiates work and returns a polling ID.
2. The engine stores it, marks the step waiting and polls the connector independently of the app.
3. A final HTTP `200` is a success; explicit mapping controls stored state and returned attributes. Final errors follow rejection or technical retry rules.
4. **Open:** how "still processing" is represented; `202 Accepted` is a candidate.

## Still open

- Duplicate step submission and idempotency (repeated challenge confirmation is decided in the challenge design).
- JSON Schema dialect.
- Session claims and concurrent refresh.
- Connector start and poll contract, authentication, timeouts and retries.
