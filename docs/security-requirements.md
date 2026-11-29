# Security Requirements — Public Endpoints & OTP Abuse

**Status:** Requirements baseline (2026-11-15), revised 2026-11-29 for challenges inside steps. Quotas and rate-limit settings remain OPEN.

## Threat to address

An attacker can repeatedly create **new onboarding sessions using new IPs** and trigger thousands of billable SMS OTP requests. Session- and IP-only controls are inadequate. The first SMS in every session is attackable.

## Mandatory controls

1. **Admission before expense.** Before a billable SMS/KYC action or expensive durable workflow is started, enforce server-side abuse checks. For SMS OTP, require a CAPTCHA challenge before the first send, even from a new session/IP. Validate tokens on the server and prevent replay.
2. **Overlapping limits.** Rate limit and quota by normalized destination phone number, session, IP/network, device signals where available, and global/provider budget. Use rolling windows or equivalent protections against boundary bursts. Do not count on any single dimension. Make limits configurable; example thresholds from external feedback (3–5 sends/hour/phone, etc.) are **not approved defaults**.
3. **Resend friction without denial-of-service lockout.** Cooldowns and progressive throttling apply to resends. Avoid automatic 1–24-hour destination lockouts, which attackers can exploit to prevent a real customer from onboarding.
4. **OTP correctness.** Generate server-side only after checks; use cryptographically secure randomness, short expiry (proposed 5–10 minutes; configurable), single use, and non-plaintext verifier storage. Bound wrong-code attempts per challenge/destination/session and use constant-time comparison where applicable. Sending and verifying have distinct counters.
5. **Budget and provider controls.** Global/provider send limits, spend alerts and circuit breakers, and provider-side country/destination restrictions or fraud protection when available. Refuse sends if a mandatory limit/check cannot be reliably enforced.
6. **Public API/session protection.** Short-lived, unguessable, scoped session credentials; verify authorization on every call. Gateway/WAF, request-size limits, strict schema/transition validation, and protection against repeated creation of costly pending workflows.
7. **Observability and privacy.** Audit decisions, challenge outcomes, send/verify counts, provider errors, anomalies, and budget breaches with pseudonymized identifiers and minimal retention. Generic outward responses when needed to avoid account enumeration; alert operators on attacks.
8. **Honeypot form fields.** Support server-recognized, non-visible trap fields in public onboarding forms. A populated trap field MUST trigger rejection or an abuse response without advancing the session or calling external providers. Do not rely on honeypots alone: some assistive technology or password managers may populate hidden inputs; design fields to avoid accessibility and autofill false positives. Never disclose which field triggered detection.
9. **Minimum step interaction time.** Record a trusted server-side time when each eligible user-facing step becomes available. If a submission arrives sooner than a configurable step-specific threshold, reject or challenge it without initiating billable work. Client timestamps are not trusted; account for legitimate fast users and retries.
10. **Test the actual attack.** Simulate 6,000 first-send attempts using fresh sessions and rotating IPs for one number; ensure bot verification and per-destination/global budgets stop cost amplification. Also test distributed destination floods, replay, concurrent bursts, wrong OTP guessing, and provider failures.

## CAPTCHA provider decision (revised 2026-11-29)

- **First provider: Google reCAPTCHA Enterprise** (replaces Cloudflare Turnstile). This is a provider choice, **not** a requirement to host the application on a particular cloud.
- A **replaceable provider interface** lets adopting organizations use another service without changing the flow engine.
- The client obtains a challenge token; the server validates it with the configured provider **before** any SMS or other protected billable work. Required verification failures must fail closed, unless the flow explicitly sets `passThroughOnTechnicalError` for technical errors.
- Valid CAPTCHA does **not** override destination/global limits, spending caps, or other abuse controls.
- Avoid depending on a specific vendor pricing/free-tier claim in the core specification, as commercial terms can change.

## CAPTCHA provider flexibility

Support image selection challenges, checkbox challenges, and passive/invisible bot verification through provider adapters. These are different user experiences of the same anti-automation purpose; all required challenges MUST be verified server-side.

## Out of scope / future options

- Risk-adaptive CAPTCHA invocation, passive risk scoring, attestation, email magic links, or stronger identity factors are **possible enhancements**, not substitutes for protecting the first SMS.
- Exact rate limits, counter storage, SMS provider and fallback channel are **OPEN**.
- A phone OTP verifies access to a number; it is **not** full identity verification.

## Email verification protection (2026-11-16)

The same CAPTCHA/bot protection applies to email OTP/verification dispatch as to SMS dispatch. It is enforced server-side before invoking the delivery provider. Rate limits, anti-replay and cost controls continue to apply per destination and channel.

## Limits of the session before an onboarding is created (2026-11-29)

**Status:** applies to the planned [challenge design](challenge-design.md), which is not implemented yet. Until `START` completes, nothing is written to the database and state travels in an encrypted session. The engine therefore cannot count or revoke anything in this phase.

| Limit | Meaning |
|---|---|
| Session reuse | An older session can be sent again until it expires, for example to initiate again. Once the onboarding exists, initiate is refused and confirm needs the same proof. |
| Guessing | The engine counts no attempts. |
| New sessions | Nothing in the engine stops a client starting many sessions. |

**Providers other than CAPTCHA** (such as SMS and email OTP) MUST be designed for these limits. The provider, or a shared control that keeps its own state, MUST enforce:

- send limits per destination and a global budget, regardless of the session;
- a maximum number of wrong codes per challenge and per destination, short expiry and single use.

The mandatory controls above still apply.

**CAPTCHA** tolerates these limits: initiation calls nothing external, and every confirmation needs a token that works once. Each confirmation still consumes provider quota, so junk or repeated confirmations can exhaust it. Rate limiting (M008) is required, and pass-through on technical errors should stay off for a `START` CAPTCHA.

## Challenge destination check (2026-11-29)

**Status:** applies to the planned [challenge design](challenge-design.md), which is not implemented yet.

A client can submit one destination and ask to initiate a challenge for another, which would let it send paid messages to any number or address. The engine does not check this. Each challenge provider or external integration MUST, **before sending anything**, use the destination from the saved step input or refuse a different one. Checking only at confirmation is too late. See the [challenge provider contract](challenge-provider-contract.md).

## Challenges inside steps (2026-11-29)

**Status:** the flow format is implemented; challenges cannot be run until M016. This replaces CAPTCHA as a separate flow step.

- A challenge is part of a `START` or input step. A flow protects costly work with a CAPTCHA challenge on `START`, or on a step that comes before it.
- **Open:** that CAPTCHA is passed once, so it does not cover each later send such as a resend or a resubmission. Until this is decided, provider send limits and rate limits (M008) are what bound repeated sends. See [open questions](open-questions.md).
- **Defense in depth is mandatory:** rate limits, destination quotas, provider spending limits and circuit breakers remain independent controls; a passed CAPTCHA does not bypass them.
