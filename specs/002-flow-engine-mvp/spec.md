# Feature 002 — Flow engine MVP

**Status:** In progress; see [tasks](tasks.md).

## Goal

Run the first valuable configurable onboarding journey, end to end, through the same generic mobile API:

`phone (USER_INPUT) with a CAPTCHA challenge → phone code (USER_INPUT) with an OTP challenge → COMPLETE_ONBOARDING`.

## Acceptance scenarios

1. Load a versioned JSON flow on demand and cache it; validate its single first step (no incoming transition), step schemas, challenge blocks and separately defined transitions. New onboardings use the highest valid version of the type; running ones keep theirs. Adding a version needs no restart.
2. Phone input is stored and later steps may access only explicitly mapped data.
3. A step with a challenge returns the challenge types the app may choose from. The app initiates one and confirms it with a proof; provider names are never sent to the app.
4. A CAPTCHA challenge on the first step is verified by Google reCAPTCHA, with settings from the application config and secrets never sent to the app. Nothing is saved until the first step succeeds, and it precedes sending any SMS.
5. An OTP challenge on the phone step sends the code only to the saved number; the provider owns codes, expiry and attempt limits.
6. Persist the onboarding and every submitted step with integer `submission_version`, timestamp, data and status. A step with a challenge stays `PENDING` until the challenge is done. Resume by the `onboardingId` of a valid, unexpired session when the onboarding exists.
7. Return a new session on each successful call; only completed steps renew expiry. Client polling does not renew expiry; expired data is deleted.
8. The ending is a terminal step: success returns `step.type: COMPLETE_ONBOARDING`, rejection returns `step.type: REJECT_ONBOARDING`, both HTTP 200 with `action.type: NONE` and a generic flow-defined `payload`. No internal step is surfaced as a `step`.
9. Preserve the architecture for future async REST steps (`WAIT`), backend polling, CEL transitions and later provisioning without requiring that entire feature in the initial slice.

Challenge messages, errors and limits are in the [challenge design](../../docs/challenge-design.md). Progress is tracked in the [tasks](tasks.md).

## Security

Apply the agreed [security requirements](../../docs/security-requirements.md), including per-destination/global rate limits and provider budgets alongside challenges.

## Out of initial slice

The **larger canonical reference flow** also contains address collection and async risk assessment; these are documented for subsequent slices under `examples/flow.json`. Detailed connector response mappings, async pending HTTP status, scheduling and point-of-no-return design are deferred.

## References

- [Product-wide requirements](../../docs/product-requirements.md)
- [Architecture](../../docs/architecture.md)
- [Decision log](../../docs/decisions.md)
