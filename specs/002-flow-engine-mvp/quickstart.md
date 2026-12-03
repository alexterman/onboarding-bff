# MVP acceptance walkthrough (after implementation)

1. Start a flow by type and receive its first step; nothing is saved yet. Submit it; with a CAPTCHA challenge, initiate and confirm it, and only then the onboarding is created.
2. Receive the phone form and submit the phone number; the step stays `PENDING`.
3. Initiate the OTP challenge; confirm the code is sent only to the saved number, under the configured security controls.
4. Confirm with a wrong code (400 `CHALLENGE_FAILED`, step stays pending), then with the correct one (step completes).
5. Observe the terminal step `COMPLETE_ONBOARDING` with its `payload` and a new session.
6. Verify submission history, resumption, expiry and rejection behavior (`REJECT_ONBOARDING` step with its `payload`).

Use `examples/flow.json` for a **broader** reference with address and async risk, not as the exact MVP acceptance fixture. To try what works today, see [`local-test/`](../../local-test/README.md).
