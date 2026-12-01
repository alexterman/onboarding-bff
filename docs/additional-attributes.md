# Additional attributes

**Status:** future development (M018), not designed. Today the API accepts `additionalAttributes` and ignores them, and responses never contain them.

## Goal

Free-form data that travels with every step, including `START`, reaches whatever the step is configured with (challenges, integrations or both), and travels back to the app.

## Agreed

| Topic | Agreement | Date |
|---|---|---|
| Shape | A free-form map, passed on without being read by the engine | 2026-11-29 |
| Scope | All steps, including `START`, and their challenges | 2026-12-01 |
| Direction | To challenges and integrations, and back to the app | 2026-12-01 |
| Trust | The app chooses the values, so they are never treated as verified and never replace server-trusted values | 2026-11-29 |
| `START` | The start request's attributes are the data for everything configured on `START`; there is no extra submit | 2026-12-01 |
| Saving `START` data | If the onboarding is created, the `START` step's saved data keeps both the start attributes and those of the later `START` call; if it is not created, nothing is saved | 2026-12-01 |

## Proposed earlier, to confirm in the design

- Each request passes its own attributes to whatever it calls.
- Start attributes are encrypted into the session, so the app cannot change them while a `START` challenge is open.
- During `START`, initiate and confirm pass the start attributes and their own separately.
- Start attributes are at most 4 KB; more answers 400 `INVALID_REQUEST`.
- Only explicitly mapped integration outputs are returned to the app.

## Open questions

1. Are initiate attributes saved? Keeping them until confirm means adding them to the session.
2. In what shape is the `START` data saved, for example `{"start": {}, "confirm": {}}`?
3. Are the attributes of later steps and their challenges saved, and where?
4. What travels back to the app: what it sent, what a provider or integration returns, or both? On which responses?
5. Do attributes stay available to later steps?
6. Size limits for requests other than start, and for what comes back.
7. Is a `schema` on `START` rejected? It is accepted and ignored today.
8. Logging: the REST layer logs requests and responses in full, so attributes appear in the logs.

## Technical notes

- The provider interface has to receive the attributes on initiate and confirm.
- Kept in the session as JSON text, values come back unchanged; session logs must leave them out.
- Integrations do not exist yet (M007).

A first version covering only `START` and challenges was built and reverted on 2026-12-01 as too complex.
