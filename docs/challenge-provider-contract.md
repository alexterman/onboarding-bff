# Challenge provider contract

**Status:** agreed 2026-11-29. Implemented so far: initiate and confirm receive the `challengeId`, the saved step input and the option, and confirm the proof. The `REST` provider runs both calls from the flow; `REFUSED`, `EXHAUSTED` and `NOT_FOUND` are not mapped yet (M019). See the [challenge design](challenge-design.md).

## Calls

| Call | The engine passes | The provider returns |
|---|---|---|
| Initiate | `challengeId`, saved step input | Data for the app, `REFUSED` or `ERROR` |
| Confirm | `challengeId`, proof | `PASSED`, `FAILED`, `EXHAUSTED`, `NOT_FOUND` or `ERROR` |

The `data` an app may send with initiate is ignored by the engine today, so the provider only sees the saved step input, which was validated against the step schema.

`REFUSED` means the provider will not initiate this request, for example because the destination differs from the saved input or a send limit is reached. `ERROR` means a technical problem.

## The provider owns

- Its state, identified only by `challengeId`. It never reads or writes the engine's session or database.
- Codes, expiry and resends. Every earlier send of a challenge may remain valid until the provider expires it.
- Retry limits, answering `EXHAUSTED` when they run out. A new submission creates a new `challengeId`, so limits per destination are also required.
- Counting a try only when the proof was actually evaluated. A guess whose answer was lost, for example by a timeout, still counts if it was wrong.
- Send limits. A message that may have been sent counts, even if an error was reported.
- Protecting its own storage: requests can arrive before any onboarding exists.

## Destination check

Because initiate data is not passed on, the destination always comes from the saved input. If initiate data is passed on one day, every provider, whether in-house code or an external integration, MUST do the following before it sends or spends anything:

- take the destination (such as a phone number or email address) from the saved input, or refuse an initiate value that differs from it;
- never use a destination that exists only in the initiate data.

An external integration meets this either by building its call from the saved input, or by receiving both values and comparing them itself.

## Client data and schemas

- **Proof:** an option may configure `confirmSchema`, a JSON Schema of the proof the app sends to confirm (for example `{ "code": "…" }`). The engine shows it as `action.schema` of `CONFIRM_CHALLENGE` and checks the proof against it before it calls the provider; a mismatch answers 400 `INVALID_INPUT`. The provider still verifies the proof, and still owns retries and attempt counts: a proof that fails the schema is never sent to it, so it costs no attempt.
- **Provider data:** what initiate returns (an expiry, a site key) reaches the app as `action.data`. It is for the app's screen, not a schema.
- **Initiate:** there is no `initiateSchema`, because initiate data is not used yet.

## Configuration

The flow names each option's challenge type and provider. In-house providers read their own settings from the application config. External integrations keep their call settings in the flow.
