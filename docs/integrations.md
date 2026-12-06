# Integrations

**Status:** a `sync-rest` integration on any step is implemented (M021), and so are `INTERNAL` steps (M026). `async-rest` with `WAIT`, `${input...}` values and the `REST` challenge provider (M007) are not.

## What it is

A step can call a third party over REST and use its answer in the flow. Any step can have one, the first included: when the engine returns that step, it calls the third party and puts what it answers into the step's `payload`. The usual case is the last step, `COMPLETE_ONBOARDING` or `REJECT_ONBOARDING`.

## Internal steps

An `INTERNAL` step is a step the user never sees. It has an integration, and the engine runs it as soon as it becomes the next step: right after the step before it completes, in the same request, and again on resume if an earlier attempt failed. The app never receives an `INTERNAL` step.

- **Same as other steps:** it has its own row in `step_submissions`, its own idempotency key (`<onboardingId>:<stepId>`), and the same retries, mapped statuses, bulkhead and breaker.
- **Its result:** the integration's mapped response is saved as the step's result. A condition on the transition that leaves it can read it as `result.<field>`.
- **A flow whose `INTERNAL` step has no integration is refused when it loads.**

```json
{ "from": "risk", "if": "result.score >= 70", "then": "approved", "else": "rejected" }
```

## The REST challenge provider

A challenge option with `"provider": "REST"` runs its challenge through a third party. The flow holds the two calls, in the same format as a step's integration:

```json
{ "type": "OTP_SMS", "provider": "REST",
  "initiate": { "type": "sync-rest",
    "connectivity": { "url": "http://sms.example.com/send", "method": "POST", "retries": 0, "timeoutSeconds": 5 },
    "dataContract": {
      "request": { "payload": { "challengeId": "${challengeId}", "phone": "${input.phone}" } },
      "response": [ { "status": [200], "map": { "expiresIn": { "from": "body", "path": "$.expiresIn" } } } ] } },
  "confirm": { "type": "sync-rest",
    "connectivity": { "url": "http://sms.example.com/check", "method": "POST", "retries": 0, "timeoutSeconds": 5 },
    "dataContract": {
      "request": { "payload": { "challengeId": "${challengeId}", "code": "${proof.code}" } },
      "response": [ { "status": [200], "outcome": "PASSED" }, { "status": [400], "outcome": "FAILED" } ] } } }
```

- **Initiate:** the mapped answer is the data returned to the app.
- **Confirm:** the matching rule's `outcome` (`PASSED`, `FAILED` or `ERROR`) decides. `FAILED` and `ERROR` answer 400 `CHALLENGE_FAILED`. A status no rule covers, or a failed call, answers 500 `INTEGRATION_UNAVAILABLE`, with the same retries, bulkhead and breaker as any integration.
- **Request values:** `${challengeId}`, `${input.<field>}` (the saved step input) and, in `confirm` only, `${proof.<field>}` (what the user sent). The destination, such as the phone number, must come from `${input.<field>}`, as the provider contract requires.
- **Structured values:** an object or an array in `${input.…}` or `${proof.…}` is sent as its JSON text, like a saved value. A missing or null value is not sent: it ends the call (a missing proof field answers 400, a missing input field is a flow error).
- **Idempotency key:** `<challengeId>:initiate` for the first call, and `<challengeId>:confirm:<hash of the proof>` for the second. A code sent again keeps its key, and a corrected code gets a new one, so a provider that replays an answer per key never replays the rejection of a different code.
- **In a URL,** values from `${input.…}`, `${proof.…}` and `${stored.…}` are encoded, so a `+` or an `&` in a phone number or code cannot change the query. Values from `env.…` are inserted as written.
- **Checked when the flow loads:** a `REST` option needs both calls, and other providers must not have them. A `confirm` rule needs an `outcome`, an `initiate` rule or a step's integration must not have one, and `${input.<field>}` must name a property of the step's schema that is not in the step's `storeConfig.ignoredFields`.

## Tampering protection and what is saved

A step can prove that what the app sends back is what the step sent, for example the terms and conditions the user accepted, and it can choose what is saved.

```json
{ "id": "terms", "type": "USER_INPUT",
  "schema": { "type": "object", "required": ["accepted", "termsText", "termsVersion"], "properties": { ... } },
  "tamperingProtection": { "fields": ["termsText", "termsVersion"] },
  "storeConfig": { "ignoredFields": ["termsText"] } }
```

- **When the step is sent to the app:** the engine reads the `fields` from the step's payload (the integration's mapped answer), makes one signature (a SHA-256 hash) from them, and keeps it in the encrypted session with the step id. The app never sees it.
- **When the app submits:** it sends those fields back with the rest of its input. The engine reads the same `fields` from the request, makes the same signature and compares. The input schema is checked first (400), then the signature (403), then the transition.
- **Protected fields are strings:** a number can be written as `3` or `3.0` by different clients, so only strings are signed. Make a version a string (`\"v3\"`, not `3`). Each protected field must be a required field of the step's schema with `\"type\": \"string\"`, or the flow is refused when it loads. The order of the fields in the request does not matter.
- **A different value, or a session that did not carry this step's signature:** 403 `INPUT_TAMPERED`, and nothing is saved.
- **What is saved:** the request's input, minus the `ignoredFields` of `storeConfig`. Without `storeConfig` everything is saved. The ignored fields are removed before anything is written, also while the step waits for its challenge. The app still receives the whole payload.
- **`result` stays empty for such a step:** it holds what the system produced (a challenge's outcome, an `INTERNAL` step's answer), not the user's input.
- **A protected field cannot be only in `inputPayload`:** that payload is not sent with every action, so the signature could not be made for the other responses of the step. Put the field in `payload`.
- **Both settings are checked when the flow loads:** every protected field must be a required string field of the step's schema, and every ignored field must be a property of it, so a typo cannot silently save a field you meant to leave out.
- **The app must send the latest session:** every response carries a new session, and the signature lives in it. A session from an earlier response does not match.

## What is saved from an answer

Only what the flow maps is saved. The raw answer (status, headers, body) is not.

- **`input`:** what the user submitted, after validation.
- **`result`:** the fields your response rules map from the answer.
  - Saved for an `INTERNAL` step, and for a challenge when its `confirm` call passes.
  - Not saved for a step the user submits without a challenge. Its mapped fields only fill the payload sent to the app.
- **To route on a value, map it.** A condition and a later request read `result`, never the answer.
- **Removed:** `dataContract.storeResponse` and the `response` name in conditions. A flow that sets `storeResponse` is refused when it loads, and so is a condition that reads `response`.
- **Why:** the raw answer is a second copy of data you already mapped, and third-party data the engine does not need should not sit in the database. Diagnostics belong in logs.

Example: map what the decision needs, from the body or from the status or a header, and route on it.

```json
"response": [
  {
    "status": [200],
    "map": {
      "score": { "from": "body", "path": "$.riskScore" },
      "httpStatus": { "from": "status" }
    }
  }
]
```

```json
{ "from": "risk", "if": "result.score >= 70", "then": "approved", "else": "rejected" }
```

## Flow format

```json
{
  "id": "completed",
  "type": "COMPLETE_ONBOARDING",
  "payload": { "message": "Your account is ready" },
  "integration": {
    "type": "sync-rest",
    "connectivity": {
      "url": "http://api.example.com/post-onboarding",
      "method": "POST",
      "timeoutSeconds": 5,
      "retries": 3
    },
    "dataContract": {
      "request": {
        "headers": { "Authorization": "Bearer ${env.INTEGRATION_TOKEN}" },
        "payload": { "onboardingId": "${onboardingId}", "flowType": "${flowType}" }
      },
      "response": [
        {
          "status": [200, 201],
          "map": {
            "call": { "method": "GET", "url": { "from": "body", "path": "$.link" } },
            "accessCode": { "from": "body", "path": "$.accessId" },
            "tier": { "from": "body", "path": "$.tier", "default": "basic" }
          }
        },
        {
          "status": [400, 404],
          "map": {
            "code": { "from": "body", "path": "$.code", "optional": true },
            "requestId": { "from": "header", "name": "X-Request-Id" }
          }
        }
      ]
    }
  }
}
```

| Key | Meaning |
|---|---|
| `connectivity.url`, `method` | Where the call goes; `method` is one of GET, POST, PUT, PATCH, DELETE |
| `connectivity.retries` | Retries after a timeout or a 5xx answer |
| `connectivity.timeoutSeconds` | Timeout of each attempt |
| `dataContract.request.headers` | Extra headers; the engine always adds `Idempotency-Key: <onboardingId>:<stepId>` and `X-Onboarding-ID` |
| `dataContract.request.payload` | The request body; sent for `POST`, `PUT` and `PATCH` |
| `dataContract.response` | A list of rules: each says which statuses it covers and how that answer fills the step's `payload` (see below) |

`connectivity` says how to call (where, how often, how long); `dataContract` says what is sent and what is used from the answer. `url`, `method`, `retries`, `timeoutSeconds` and `dataContract.response` are required: nothing is assumed for the operator. `dataContract.request`, with its `headers` and `payload`, may be left out, which means none.

## Response rules

Each rule has `status` (exact codes and/or classes such as `"4xx"`) and `map`, an object that becomes part of the step's `payload`. The answer's status picks the rule: an exact code beats a class. A status no rule covers is an error. A status may appear in one rule only, and the list may not be empty.

A value in `map` is copied as written, unless it is an object with `from`:

| `from` | Gives | Needs |
|---|---|---|
| `body` | A value of the JSON body, found with a JSONPath (brackets, filters, wildcards and `..` all work) | `path`, starting with `$` |
| `header` | A response header, name in any case | `name` |
| `status` | The status code as a number | |
| `text` | The raw body, whatever it is | |
| `template` | Text mixing values, such as `/accounts/${body:$.id}?r=${header:X-Region}` | `value`; references are `${body:<path>}`, `${header:<name>}`, `${status}`, `${text}` |

A value that is missing, or JSON `null`, fails the call, unless it has `"optional": true` (the field is left out) or `"default": <value>` (used instead). A body that is not JSON counts as missing for `body`, while `text` and `header` still work, so a `204` with only a `Location` header can be mapped. Redirects are not followed, so a `3xx` is an answer like any other. Paths, sources and statuses are checked when the flow loads.

## Values inside `${...}` in the request

Only these names work in the URL and in `dataContract.request`:

| Name | Value |
|---|---|
| `onboardingId`, `flowType`, `flowVersion` | From the onboarding |
| `env.NAME` | The environment variable or setting `NAME`, so secrets never live in a flow |
| `stored.<stepId>.input.<field>` | A field of the input saved for an earlier step, for example `${stored.contact-details.input.phone}` |
| `stored.<stepId>.result.<field>` | A field of the result saved for an earlier step, for example an `INTERNAL` step's `score` |

A flow using any other name, or an `env.` name that is not set, is refused when it loads.

**Saved values** are the data collected so far, in the order the user went (a step submitted again counts once, with its latest data). They work in every integration, on any step including `INTERNAL` ones.
- **Checked when the flow loads:** the step must exist and not be the step itself, an `input` field must be a property of that step's schema, and it must not be listed in that step's `storeConfig.ignoredFields`, because an ignored field is never saved.
- **The first step cannot use saved values,** because nothing was saved before it.
- **If a value is missing at the time of the call,** for example an optional field the user left out, or an earlier step that is not on this path, the call ends the onboarding as `FAILED` (409 `ONBOARDING_FAILED`), on an `INTERNAL` step and on any step that is not the last. On a last step, a completing or rejecting one, the onboarding keeps its status and the call answers 500.
- **Step ids and fields are separated by dots,** so an id used in a placeholder must not contain a dot. Hyphens are fine. In a CEL condition write a hyphenated id as `stored["contact-details"]`.

## What the app sees

The app never sees the third party's answer. It gets the step's `payload` with only the mapped fields, so a field that no rule maps never reaches it. A `USER_INPUT` step returns it as `payload` too. The documented terminal `payload` fields are:

| Field | Meaning |
|---|---|
| `message` | Text to show |
| `call` | `method` and `url` the app makes next |
| `accessCode` | What the app exchanges for a token |

## When it is called

Every time the engine returns that step: when the step before it completes, and on later next-step calls, so a step the user comes back to calls again. Nothing from the answer is saved, and the third party must be safe to call again; the `Idempotency-Key` stays the same for one onboarding and step.

## Failures

| Situation | Result |
|---|---|
| Timeout, or a 5xx no rule covers | Retried, up to `retries` times, without a pause |
| Any other status no rule covers, or a required value missing | Not retried. On an `INTERNAL` step, or any step that is not the last, this is permanent: the onboarding ends as `FAILED` and the call answers 409 `ONBOARDING_FAILED` |
| A status a rule covers, even 4xx or 5xx | An answer, not retried |
| More calls to one host at the same time than `INTEGRATION_BULKHEAD_LIMIT` | The extra calls are refused at once, 500 `INTEGRATION_UNAVAILABLE` |
| A host failed too often (see below) | Calls to it are refused for a while without reaching it, 500 `INTEGRATION_UNAVAILABLE` |
| Still failing | 500 `INTEGRATION_UNAVAILABLE`. A terminal step's onboarding stays `COMPLETED`. On an `INTERNAL` step the onboarding stays where it was, and resuming runs the step again, until the onboarding expires |
| `async-rest` type | The flow is refused when it loads |

We never answer with 502, 503 or 504, so they cannot be mistaken for infrastructure errors.

## Technical notes

- The call uses the Quarkus REST client through the JAX-RS client API. One client is kept per host (scheme, host and port) and timeout and reused, so each third party has its own connection pool and a slow one cannot use up another's. `INTEGRATION_HTTP_POOL_SIZE` (required, no default) sets how many connections each host may use at once, per pod.
- Retries, the bulkhead and the circuit breaker come from SmallRye Fault Tolerance, built in code because the retry count comes from each flow:
  - **Retry:** `retries` from the flow, with a pause of `INTEGRATION_RETRY_DELAY` (and a little jitter) between attempts.
  - **Bulkhead:** at most `INTEGRATION_BULKHEAD_LIMIT` calls to one host at the same time; the others are refused, not queued.
  - **Circuit breaker:** per host. When, over the last `INTEGRATION_BREAKER_REQUEST_VOLUME` calls, at least `INTEGRATION_BREAKER_FAILURE_RATIO` failed (timeouts, connection errors and unmapped 5xx), calls to that host are refused for `INTEGRATION_BREAKER_OPEN_DURATION`.
  - All five settings are required and have no default. They apply per pod.
- Micrometer publishes `ft.retry.*`, `ft.bulkhead.*` and `ft.circuitbreaker.*` metrics for each host. The REST client itself brings no `http_client_*` metrics.
- Tests use WireMock inside the test run; the demo uses a WireMock container in `docker-compose.yml`.
