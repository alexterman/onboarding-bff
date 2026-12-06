# Conceptual Data Model (NOT database schema)

**Status:** Preliminary. Entity names and fields are subject to design review.

| Entity | Candidate fields / role |
|---|---|
| `FlowDefinition` (table `flow_definitions`) | `id`, `document` (the flow JSON, holding `id`, `type` and `version`); one row per type and version, never edited |
| `StepDefinition` | `id` (business-defined screen or system activity), `type` (`USER_INPUT`, `INTERNAL`, or terminal `COMPLETE_ONBOARDING` / `REJECT_ONBOARDING`), `schema` (one or many fields; optional when the step has a `challenge`), optional `challenge` (`options`, `passThroughOnTechnicalError`), optional `integration`, generic `payload` (terminal steps). Transitions are declared at flow level. |
| `Onboarding` (table `onboardings`) | `onboardingId` (authoritative JWT claim and DB lookup key), `flowType`, `flowVersion` (the version the onboarding started with), `status` (`IN_PROGRESS`, `COMPLETED`, `REJECTED`), `createdAt`, `expiresAt`. The current step is not stored: it is derived from the history of completed steps. |
| `StepExecution` (table `step_submissions`) | `onboardingId`, `stepId`, `submission_version` (integer attempt counter), `submitted_at`, `input`, `status` (`PENDING` while a challenge is open; `COMPLETED` and `PASSED_THROUGH` move the flow forward), `result`, `challenge_id`. Only the latest submission of an onboarding can be the pending challenge. Input that fails schema validation is rejected before the database and is not recorded. |
| `PendingAction` | `onboardingId`, step/action reference, deadline, dispatch status, external result status |
| `TransitionRecord` | from/to steps, reason, version, timestamp, sequence number |
| `OutboxMessage` | message ID, type, correlation, dispatch status, retry metadata (if outbox adopted) |

A step is not synonymous with a field; `WAITING` represents execution state rather than a mandatory declared step type. V1 flow edges go forward only (conditional branching allowed; no cycles or nested subflows).

The engine keeps no challenge table and no provider state: providers keep their own, identified by `challengeId`. Provider output must be explicitly mapped to stored attributes and mobile-safe response data.

## Tentative state machine

`CREATED` -> `ACTION_REQUIRED` / `EXECUTING` -> `WAITING` (async) -> `EXECUTING` / `ACTION_REQUIRED` -> `COMPLETED` or `REJECTED`; technical faults may enter `FAILED` / retryable states. This is **an example**, not an approved finite state machine.

## Data handling constraints

- Sensitive input/output may require encrypted blobs and limited-access references, not unrestricted event payloads.
- Bind every input/output to a session, flow version, step `submission_version`, and authorization context.
- Model `businessRejected` distinctly from `technicalFailed`.
- `onboardingId` correlates a journey but does not authenticate event producers or uniquely identify multiple pending operations; associate the waiting step/action and verify the event source.
- Define deletion behavior for both stored PII and outstanding asynchronous work.

## Open issues

How many simultaneous pending actions? Parallel step execution? Deterministic ordering? How to mark downstream results stale after edits? Data residency? What must be evented vs stored?

## Historical edits and invalidation

`input` is the validated data the user submitted. `result` is the mapped business data the engine produced for the step (an `INTERNAL` step's mapped answer, or a challenge's mapped confirmation). Raw integration answers are not stored; see the [decision](../../docs/decisions.md).

Each resubmission creates a new step record with an incrementing integer `submission_version`, timestamp, user input, and status. The latest valid attempt is effective; older attempts are retained. A resubmission of an earlier step marks every subsequent step execution/result invalid for the current path. Forward progression can then recompute downstream work. Introduce a conceptual **point-of-no-return** constraint for irreversible steps; representation and persistence are TBD.

## Multiple flow types (agreed)
A flow has an industry-agnostic `type` (e.g., `RETAIL_SIGNUP`, `PERSONAL_BANKING`) alongside its `id` and `version`. The client app supplies the type at onboarding start; the server uses the highest valid version. Multiple flow types can exist concurrently.
