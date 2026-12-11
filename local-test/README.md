# Local end-to-end test

Runs a two-step onboarding: first name, last name, completed. Run the commands from the project root.

## 1. Start the service

```sh
cp .env.example .env         # once
podman machine start         # after each reboot
podman compose up -d
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
./gradlew quarkusDev         # http://localhost:8099
```

## 2. Add the flow

In a second terminal, once the service is running:

```sh
./local-test/insert-flow.sh
```

It adds `demo-flow.json` (type `DEMO`). Running it again changes nothing.

## 3. Run the requests

In Postman, run the requests of the `Onboarding BFF - DEMO flow` collection in order. The session JWT is saved automatically.

| Request | Expected `step.id` |
|---|---|
| 1. Start onboarding | `first-name` |
| 2. Submit first name | `last-name` |
| 3. Submit last name | `onboarding-completed`, with `Welcome!` |
| 4. Get next step | `onboarding-completed` |

## Demo bank web page: the banking onboarding

A demo bank with the full onboarding: package, terms, phone code, document, identity check, then an account page. The flow is `banking-flow.json` (type `SIGNUP`, version 13).

```sh
podman compose up -d                                  # postgres and WireMock (with CORS on)
./local-test/insert-flow.sh local-test/banking-flow.json
./gradlew quarkusDev                                  # http://localhost:8099
./local-test/web-server.py                            # open http://localhost:3000
```

Click **Sign up** and follow the screens.

| Screen | What happens |
|---|---|
| Pick your account | The three packages come from the third party (`GET /products`) |
| Terms | The text and its version come from the third party when the step is sent; the engine signs both, so the page cannot change them, and saves only the version, not the text |
| Phone | Any number; the code is `4422` (anything else is refused) |
| Upload your ID | The page uploads to the third party itself and sends only the `documentId` to the engine |
| Verify your identity | The page starts the identity SDK at the third party, the engine initiates the check, the page takes the selfie from the third party, and the engine confirms |
| Wait about 3 seconds | The engine runs the fraud check and opens the account |
| Account page | Shows what the browser collected and the access code |

**To see the rejection path**, choose **ID card** as the document type: the fraud check then scores 55 instead of 88, and anything below 70 ends on the rejected screen.

The calls to the engine and to the third party are listed under the page. After inserting a new flow version, restart the service or wait 10 minutes. `WEB_PORT` and `ENGINE_URL` change the defaults of the web server.

**WireMock** (`bank-integrations`, port 9091, `INTEGRATIONS_PORT`) plays every third party; its stubs are in `local-test/wiremock/mappings`. It runs with `--enable-stub-cors` because the page calls it from the browser. After adding stubs or changing the compose file, recreate it: `podman compose up -d --force-recreate bank-integrations`.

| Stub | Called by | Answer |
|---|---|---|
| `GET /products` | the engine | the three packages shown as cards |
| `GET /terms` | the engine | terms text and version |
| `POST /otp/send`, `/otp/check` | the engine | sent to the number; `4422` passes, others 400 |
| `POST /documents/upload` | the page | a `documentId`; `doc-risky-…` for an ID card. The page sends the photo, scaled down to at most 1280 px wide |
| `POST /kyc/sdk/initialize`, `/kyc/sdk/selfie` | the page | `sdkSessionId`, `verificationId` |
| `POST /kyc/initiate`, `/kyc/confirm` | the engine | `sdkToken`; 200 passes |
| `POST /fraud/assess` | the engine | score 88 after 3 seconds; 55 for `doc-risky-…` |
| `POST /accounts/open` | the engine | an `accessCode` |
| `POST /onboarding:complete` | the engine | the account link and the same `accessCode` |

The older `signup-flow.json` (address and email, version 10) is still in the folder, but version 13 replaces it once inserted.

## Check the database

```sh
podman exec onboarding-bff-postgres psql -U onboarding -d onboarding \
  -c 'SELECT id, flow_type, flow_version, status FROM onboardings' \
  -c 'SELECT onboarding_id, step_id, input, status FROM step_submissions ORDER BY id'
```

## Change the flow

Edit `demo-flow.json`, **raise `version`**, and run `insert-flow.sh` again. New onboardings use it after a restart or within 10 minutes.

## Start from an empty database

```sh
podman compose down -v       # deletes all local data
```

Then start again from step 1.
