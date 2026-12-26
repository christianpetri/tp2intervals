# AGENTS.md

## Project Structure

- `boot/` - Kotlin/Spring Boot backend (JDK 21)
- `ui/` - Angular 17 frontend
- `electron/` - Electron desktop app wrapper
- `cypress/` - End-to-end tests

## Build Commands

Commands below use Bash and are run from the repository root. On Windows,
use `gradlew.bat` and the equivalent shell commands.

### Backend

```bash
(cd boot && ./gradlew test)          # Run unit and integration tests
(cd boot && ./gradlew test --tests '*ClassName')  # Run a focused test class
(cd boot && ./gradlew build)         # Build the JAR and run checks
(cd boot && ./gradlew bootJar)       # Build the JAR without running tests
(cd boot && ./gradlew ktlintCheck)   # Check Kotlin style
(cd boot && ./gradlew ktlintFormat)  # Format Kotlin sources
```

Kotlin style checks use `boot/ktlint-baseline.xml`; do not regenerate the
baseline just to hide new violations.

### Frontend

```bash
(cd ui && npm run build)
(cd ui && ./node_modules/.bin/ng test --watch=false --browsers=ChromeHeadless)
```

Install dependencies with `(cd ui && npm ci)` when needed. The test command
requires Chrome or Chromium and uses `CHROME_BIN` if needed.
Use the direct Angular CLI command for one-shot headless tests. Current npm versions
can consume `--watch` and `--browsers` as npm options instead of forwarding them.

### Electron App

Start the backend separately with `(cd boot && ./gradlew bootRun)` before
starting Electron; development mode connects to `http://localhost:8080` and
starts the UI development server itself. Install UI and Electron dependencies
with `npm ci` in each directory when needed.

```bash
(cd electron && npm start)
```

### End-to-End Tests

Build the UI and executable JAR as described below, then start the app.
Wait for its health endpoint before running Cypress, and stop it afterwards.
Install Cypress dependencies with `(cd cypress && npm ci)` when needed.
Verify port 8080 is free; never stop an unrelated process to free it.
Use an isolated test database and synthetic provider configuration, not
production data or credentials. The default SQLite URL is relative to the
working directory and can point to an existing database.
Before starting the JAR, set the datasource URL, username, and password to test
database values (never production values), and verify that none point to
production. Do not start the JAR if this cannot be confirmed.

```bash
(
  java -jar boot/build/libs/tp2intervals.jar &
  APP_PID=$!
  trap 'kill "$APP_PID" 2>/dev/null || true' EXIT
  for attempt in $(seq 1 60); do
    kill -0 "$APP_PID" 2>/dev/null || exit 1
    if curl --fail --silent http://localhost:8080/actuator/health |
      grep -q '"UP"'; then
      kill -0 "$APP_PID" 2>/dev/null || exit 1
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
  `(cd ui && npm run build)`, copy `ui/dist/ui/browser` into
  `boot/src/main/resources/static`, then run
  `(cd boot && ./gradlew bootJar)`. Do not commit the copied files.
- Version: the entire contents of `boot/version` (a single line such as
  `1.2.3`) is the application version; the JAR filename does not include it.
- Backend tests use WireMock helpers in `boot/src/test/kotlin/config/mock/`.
- Integration tests named `*IT.kt` run with `./gradlew test`.
- Frontend uses SCSS, Angular Material, proxy config at `ui/src/proxy.conf.json`
- Spring Boot manages the Jackson version. Use Jackson 3 `tools.jackson` APIs;
  shared Jackson annotations still use `com.fasterxml.jackson.annotation`.
- Do not commit credentials, local databases, logs, generated static assets, or
  build caches such as `boot/.kotlin/`.
