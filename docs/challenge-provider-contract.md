# Challenge provider contract

**Status:** agreed 2026-11-29. Implemented so far: initiate receives the `challengeId`, confirm the `challengeId` and proof. See the [challenge design](challenge-design.md).

## Calls

| Call | The engine passes | The provider returns |
|---|---|---|
| Initiate | `challengeId`, saved step input, initiate data, additional attributes | Data for the app, `REFUSED` or `ERROR` |
| Confirm | `challengeId`, proof, additional attributes | `PASSED`, `FAILED`, `EXHAUSTED`, `NOT_FOUND` or `ERROR` |

Saved step input and initiate data are passed separately. Saved input was validated against the step schema; initiate data was not. During `START`, the start attributes and the request's attributes are also passed separately.

`REFUSED` means the provider will not initiate this request, for example because the destination differs from the saved input or a send limit is reached. `ERROR` means a technical problem.

## The provider owns

- Its state, identified only by `challengeId`. It never reads or writes the engine's session or database.
- Codes, expiry and resends. Every earlier send of a challenge may remain valid until the provider expires it.
- Retry limits, answering `EXHAUSTED` when they run out. A new submission creates a new `challengeId`, so limits per destination are also required.
- Counting a try only when the proof was actually evaluated. A guess whose answer was lost, for example by a timeout, still counts if it was wrong.
- Send limits. A message that may have been sent counts, even if an error was reported.
- Protecting its own storage: requests can arrive before any onboarding exists.

## Destination check

The engine does **not** compare the saved input with the initiate data. Every provider, whether in-house code or an external integration, MUST do the following before it sends or spends anything:

- take the destination (such as a phone number or email address) from the saved input, or refuse an initiate value that differs from it;
- never use a destination that exists only in the initiate data.

An external integration meets this either by building its call from the saved input, or by receiving both values and comparing them itself.

## Configuration

The flow names each option's challenge type and provider. In-house providers read their own settings from the application config. External integrations keep their call settings in the flow.
