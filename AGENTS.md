# AGENTS.md

## Project Structure

- `boot/` - Kotlin/Spring Boot backend (JDK 21)
- `ui/` - Angular 17 frontend
- `electron/` - Electron desktop app wrapper
- `cypress/` - End-to-end tests

## Build Commands

### Backend

```bash
(cd boot && ./gradlew build)    # Build executable JAR + run tests
(cd boot && ./gradlew test)     # Run tests
(cd boot && ./gradlew bootJar)  # Build executable JAR without tests
(cd boot && ./gradlew ktlintCheck)   # Check Kotlin style
(cd boot && ./gradlew ktlintFormat)  # Format Kotlin sources
```

### Frontend

```bash
(cd ui && npm ci && npm run build)
(cd ui && ./node_modules/.bin/ng test --watch=false --browsers=ChromeHeadless)
```

Use the direct Angular CLI command for one-shot headless tests. Current npm versions
can consume `--watch` and `--browsers` as npm options instead of forwarding them.

### Electron App

Start the backend separately with `(cd boot && ./gradlew bootRun)` before
starting Electron; development mode connects to `http://localhost:8080`.

```bash
(cd ui && ./node_modules/.bin/ng build --base-href=./)   # Build UI first
(cd electron && npm start)                                # Dev mode
```

### End-to-End Tests

Build the UI and executable JAR as described below, then start the app.
Wait for its health endpoint before running Cypress, and stop it afterwards.
Use a free port 8080 and a test database, not production credentials.
Before starting the JAR, set the datasource URL, username, and password to test
database values (never production values). Do not start the JAR if any of these
point to production.

```bash
(
  java -jar boot/build/libs/tp2intervals.jar &
  APP_PID=$!
  trap 'kill "$APP_PID" 2>/dev/null || true' EXIT
  for attempt in $(seq 1 60); do
    kill -0 "$APP_PID" 2>/dev/null || exit 1
    if curl --fail --silent http://localhost:8080/actuator/health |
      grep -q '"UP"'; then
      npm test --prefix cypress
      exit $?
    fi
    sleep 2
  done
  echo "Backend did not become healthy" >&2
  exit 1
)
```

## Key Facts

- JAR output: `boot/build/libs/tp2intervals.jar`
- UI is built to `ui/dist/ui/browser` and copied to
  `boot/src/main/resources/static` during CI
- To run the full app locally, build the UI with
  `(cd ui && npm ci && npm run build)`, copy `ui/dist/ui/browser` into
  `boot/src/main/resources/static`, then run
  `(cd boot && ./gradlew bootJar)`. Do not commit the copied files.
- Version: the entire contents of `boot/version` (a single line such as
  `1.2.3`) is the application version; the JAR filename does not include it.
- Backend tests use WireMock helpers in `boot/src/test/kotlin/config/mock/`.
- Integration tests named `*IT.kt` run with `./gradlew test`.
- Frontend uses SCSS, Angular Material, proxy config at `ui/src/proxy.conf.json`
