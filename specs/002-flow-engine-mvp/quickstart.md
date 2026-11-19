# MVP acceptance walkthrough (after implementation)

1. Start flow by type and receive the entry step (the phone form in the example).
2. Submit phone, receive CAPTCHA challenge, verify it server-side.
3. Invoke OTP initiation, confirm SMS connector called exactly under the configured security controls.
4. Receive OTP code schema, submit code; wrong code follows attempt policy, correct code advances.
5. Observe the terminal step `COMPLETE_ONBOARDING` with its `payload` and a refreshed JWT.
6. Verify submission history, resumption, expiry and rejection behavior (`REJECT_ONBOARDING` step with its `payload`).

Use `examples/flow.json` for a **broader** reference with address and async risk, not as the exact four-step MVP acceptance fixture.
