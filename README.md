[![Build branches](https://github.com/freekode/tp2intervals/actions/workflows/branch.yml/badge.svg)](https://github.com/freekode/tp2intervals/actions/workflows/branch.yml)
[![release](https://img.shields.io/github/release/freekode/tp2intervals)](https://github.com/freekode/tp2intervals/releases/latest)

[![ko-fi](https://ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/E1E6W6XZP)

# Third Party to Intervals.icu

App to sync workouts between TrainingPeaks, TrainerRoad and Intervals.icu.

Runs on MacOS (DMG), Windows (EXE installer), Linux (AppImage). Alternatively there is Docker image and executable JAR.

All files are available for download on [Release page](https://github.com/freekode/tp2intervals/releases/latest).

**Only for educational purposes**

<img src="https://github.com/freekode/tp2intervals/blob/main/docs/tp.png?raw=true" width="25%"><img src="https://github.com/freekode/tp2intervals/blob/main/docs/tr.png?raw=true" width="25%">

* [List of features](#list-of-features)
    + [Calendar sync](#calendar-sync)
* [Configuration](#configuration)
    + [Intervals.icu](#intervalsicu)
    + [TrainingPeaks](#trainingpeaks)
    + [TrainerRoad](#trainerroad)
* [Other ways to run the app](#other-ways-to-run-the-app)
    + [Executable JAR](#executable-jar)
    + [Docker](#docker)
* [FAQ](#faq)
    + [General](#general)
    + [Info regarding scheduling for the next day with TrainingPeaks free account](#info-regarding-scheduling-for-the-next-day-with-trainingpeaks-free-account)
* [Troubleshooting](#troubleshooting)
    + [How to get logs](#how-to-get-logs)
    + [How to record HAR file](#how-to-record-har-file)



**New Docker image location ⚠️**

**New image url: `ghcr.io/freekode/tp2intervals`**

Old image url: `ghcr.io/freekode/tp2intervals/tp2intervals`

**TrainerRoad Updates**

I don't have access to TrainerRoad anymore. Account, which I used, cancelled subscription. I don't use the platform and it's too expensive to have it for occasional fixes.
To fix issues I can only relay on logs and HAR files from you.

## List of features

**TrainingPeaks**

Athlete account
* Sync planned workouts between Intervals.icu and TrainingPeaks over a selected date range
* Copy a TrainingPeaks plan to Intervals.icu
* Create training plan or workout folder on Intervals.icu from planned workouts on TrainingPeaks

Coach account
* Copy a TrainingPeaks plan or workout library to Intervals.icu

**TrainerRoad**
* Sync planned workouts in calendar from TrainerRoad to TrainingPeaks or Intervals.icu
* Copy workouts from TrainerRoad library to Intervals
* Create training plan or workout folder on Intervals.icu from planned workouts on TrainerRoad

### Calendar sync

- **Add missing** copies workouts that do not match an existing destination event. In a manual preview, all additions are selected by default; deselect any you do not want.
- **Copy once** (TrainingPeaks ↔ Intervals.icu) leaves confirmed copies unchanged. Known missing copies are checked when possible and skipped rather than recreated.
- **Mirror** can change existing workouts and, depending on the destination, remove eligible workouts. Preview changes carefully.

Manual sync offers a preview; recurring jobs sync today. Back up app data, including the ledger: recovery after data loss is not guaranteed. Uncertain matches and provider writes may require manual review.

For TrainingPeaks → Intervals.icu, all three modes write `tp2i:v1:tp:<workout-id>` as the event `external_id` and recognize older raw TrainingPeaks IDs. Copy once searches the selected range plus configurable lookback/lookahead windows (90 days each by default; 1–365 days). A copy with no recorded link or identifiable candidate may be created again, including when an existing event is outside the search window. Multiple matches are skipped for review; a matched event on a different date is not moved.

Mirror skips raw numeric IDs that lack a matching TrainingPeaks description marker, because they may belong to another integration. An unresolved Copy once move note is reported and blocks a new copy when no matching event is found.

See the [calendar sync guide](doc/calendar-sync.md) for mode details, scheduling, recovery limits, and safety warnings.

### Library copy

Library copies have no preview. Copying a plan or calendar selection creates a new Intervals.icu plan or folder; a failure can leave partial changes. For TrainingPeaks athlete accounts, copying a plan may temporarily apply it to the TrainingPeaks calendar before removing it. If removal fails, it may remain, and other calendar workouts in that period may also be copied. Some TrainingPeaks folder workouts may be skipped if conversion fails. Check the source and destination afterward.


## Configuration
Before using the application you need to configure access to platforms.
Connect only the platforms needed for your chosen sync. For example, TrainerRoad-to-TrainingPeaks
sync does not require Intervals.icu. If using Intervals.icu, provide both its API key and athlete ID.

After you gather the required configuration, click **Save settings**.
If everything is fine, you will be redirected to the home page.

If your configuration is wrong. You will see an error that there is no access to particular platform.
Check all your values and save configuration again.

### Intervals.icu
Copy API key and Athlete Id from [Settings page](https://intervals.icu/settings) in Developer Settings section on Intervals.icu web page.
Use **Test connection** to check the entered API key and athlete ID without saving them.
On success, the athlete's display name is shown when available.

### TrainingPeaks
To use TrainingPeaks copy all cookies from request `https://tpapi.trainingpeaks.com/users/v3/token` and put it on Configuration page.
The app automatically will remove redundant parts and only require cookie will remain. Follow guide below how to do that.

The app requires `Production_tpAuth` cookie (key and value, smth like `Production_tpAuth=very_long_string`).
Another guide is [available here](https://forum.intervals.icu/t/implemented-push-workout-to-wahoo/783/87)

<img src="https://github.com/freekode/tp2intervals/blob/main/docs/tp_guide.png?raw=true">

### TrainerRoad
Configuration is very similar to TrainingPeaks. Copy the cookies from a TrainerRoad request such as
`https://www.trainerroad.com/app/api/member-info` and put them on the Configuration page.
The app automatically will remove redundant parts and only require cookie will remain. Follow guide below how to do that.

Cookie `SharedTrainerRoadAuth` (key and value, smth like `SharedTrainerRoadAuth=very_long_string`) is required for the TrainerRoad API features.

The Configuration page can also save a private TrainerRoad calendar URL or code,
stored alongside other credentials. Test calendar connection checks the entered
value without saving it. The separate **Sync TrainerRoad calendar feed** option
does not require the TrainerRoad API cookie.

Calendar-feed sync mirrors today only to one destination per job. Manual
previews and recurring jobs use the server-resolved scheduler date and timezone,
so a browser in a different timezone still previews the date the job will sync.
Preview before syncing or scheduling; recurring jobs use the existing interval
and run only while the app is running. An event's time takes precedence
over the optional default start time. With neither, an existing destination time
is preserved on updates; new Intervals.icu events default to midnight, while
TrainingPeaks events have no planned time. Calendar copies are marked `(from calendar)`
and use identities separate from the TrainerRoad API sync, which may therefore
create a second copy if both sources target the same calendar.
TrainingPeaks matching only checks today's events, so moving a previously synced
workout to another date may leave the old copy and create a second one.

The feed does not include power steps. Duration and planned load are copied when
available. Decimal TSS, IF and kJ are sent to TrainingPeaks when present;
Intervals.icu receives TSS rounded to an integer. The internal TrainingPeaks API
accepted these fields in one Basic-account test. A minimal direct-API Premium
create/read/delete test succeeded, but full-sync and workout-data fidelity
remain unverified; see the [sync verification guide](doc/verify-sync-endpoints.md).
When the feed has no TSS, mirror updates retain the destination's planned load.
Calendar-feed updates retain linked identities and reject conflicts. Mirror updates
also retain copy-tracking records and reject malformed records.
Fueling recommendations may differ from a structured workout; these fields have
not been shown to affect Fuelin comment write-back.
TrainingPeaks account tier and timezone are provider-reported and cached. A
successful TrainingPeaks connection test clears the saved account's cached
details; testing a different cookie does not save it. For a Basic account, the
sync screen warns when the selected range extends past today in the reported
TrainingPeaks timezone. The provider's exact cutoff is unverified; the warning
does not prevent a sync. The calendar-feed sync remains today-only.
Unrecognized events are reported for review. Mirror updates marked copies and
removes them for explicit cancellations; absence from the feed alone does not
prove deletion and is skipped for review. Completed or paired workouts are
protected when identifiable, but a completion can race with a write.

Removing HTML tags from TrainerRoad descriptions is recommended and enabled by default for new configurations.
Existing settings are preserved. This can prevent repeated updates when TrainingPeaks changes HTML formatting.

The unofficial, reverse-engineered API notes and sanitized example responses are documented in
[docs/trainerroad-api/](docs/trainerroad-api/README.md).

<img src="https://github.com/freekode/tp2intervals/blob/main/docs/tr_guide.png?raw=true">

Be aware, Firefox cuts long strings in Dev Tool window. Copy cookie value with right click -> Copy Value.

## Backend tests

Run `gradlew test` from the `boot` directory. The TrainerRoad and TrainingPeaks workout service integration
test classes are disabled until their provider interactions are mocked: they depend on real calendar data and
can create or delete workouts. Other integration tests continue to run against isolated test endpoints.

### Backend API for agent-assisted testing

With the backend running, its OpenAPI JSON is available at
`http://127.0.0.1:8080/v3/api-docs` (use port `44864` for the Electron profile).
It describes workout, activity, library, and schedule endpoints; configuration and
credential endpoints are excluded from the document, not disabled.
GitHub Copilot can inspect the document and use an available local HTTP or
terminal tool to call the API; the document itself does not execute requests
or grant tool access.

The backend API is not protected by an authentication mechanism in this setup.
Restrict access to trusted local clients and do not expose it to untrusted
networks (for example, launch the JAR with `--server.address=127.0.0.1`);
excluding an endpoint from OpenAPI is not access control. Configure
providers separately and never send credentials, configuration responses or
private provider data to an external service.

For real-provider testing, ask Copilot to:

1. Check `/actuator/health` and list existing schedules before testing.
2. Use a user-approved test date and accounts. Preview a calendar sync via
   `/api/workout/copy-calendar-to-calendar/preview` when supported.
3. Show the planned changes and obtain explicit approval before every write,
   deletion or schedule change. Mirror can delete workouts and execution is not
   transactional; a preview is not a guarantee against external changes.
4. Pass the reviewed `previewActions` as `expectedActions` on execution and,
   for TrainerRoad Mirror, the reviewed `unidentifiedActivityDates` as
   `expectedUnidentifiedActivityDates`. Re-preview if the plan changes.
5. Report errors and skipped workouts, and clean up only identified,
   user-approved test data.

Previews require a `trainerRoadSyncMode`; not every operation has a preview.
See the [sync verification guide](doc/verify-sync-endpoints.md) for a complete
example and additional precautions.

## Other ways to run the app
### Executable JAR
The project has executable jar with web UI. It requires JDK 21. To run jar:
```shell
java -jar tp2intervals.jar
```

By default, UI is available on `http://localhost:8080`. To change port start jar with parameter:
```shell
java -Dserver.port=9090 -jar tp2intervals.jar
```

### Docker
Docker image publication is currently paused; existing images may still be available.
Maintainers can use the [Docker CI handoff](doc/docker-ci.md) to review and restore it.
The existing release image example below mounts a database file; create that file on
the host before starting Compose and back it up. The current repository Dockerfile
instead uses `/data` and is not yet published as this release image. Do not change
the mount when using an existing release image. The `latest` tag can change; use
a known version or digest after verifying that it uses the same database path.

```yaml
services:
  app:
    image: ghcr.io/freekode/tp2intervals:latest
    container_name: tp2intervals
    volumes:
      - ./tp2intervals.sqlite:/tp2intervals.sqlite
    ports:
      - '8080:8080'
```

To use `http://localhost:9090` instead, change the port mapping to
`'127.0.0.1:9090:8080'` and run `docker compose up -d` again. Port 8080
remains the app's port inside the container; `127.0.0.1` limits access to the
Docker host.

For an experimental low-memory setup using the separately published AMD64 test
image, see [deploy/low-memory/compose.yaml](deploy/low-memory/compose.yaml).
From the repository root, start it with:

```shell
docker compose -f deploy/low-memory/compose.yaml up -d
```

The 512 MiB container limit is not a host memory requirement: Docker, the OS,
and other services need additional RAM. This configuration is not suitable for
a host with only 498 MiB usable RAM. Verify free memory, test representative
sync workloads, and monitor for out-of-memory kills before relying on it.
This setup uses a separate volume at `/data`; it does not migrate the existing
release image's database. Back up the database before any migration. The port
is bound to localhost; use an SSH tunnel to access it from another computer.

## FAQ

### General
* Sampled TrainerRoad ramps are approximated as constant-target steps, not continuous ramps.
* **MacOS arm64** Error: `"tp2intervals" is damaged and can’t be opened.`
  Run command in terminal `xattr -d com.apple.quarantine /Applications/tp2intervals.app` and then open app again
* **MacOS** app is not signed. Usually you need to open it twice
* **Windows** The app will ask to access local network and Internet, you need to allow it. After all it makes HTTP requests
* More info you can find on the forum https://forum.intervals.icu/t/tp2intervals-copy-trainingpeaks-and-trainerroad-workouts-plans-to-intervals/63375

### Info regarding scheduling for the next day with TrainingPeaks free account
TrainingPeaks lists planning future workouts as a
[Premium feature](https://help.trainingpeaks.com/hc/en-us/articles/204074014-Basic-vs-Premium-Athlete-Accounts).
Basic accounts may receive HTTP 402 when syncing future workouts. TrainingPeaks' timezone and exact
boundary for this restriction are not verified; earlier observations suggested that some next-day
workouts could be accepted, but do not rely on a specific time to unlock tomorrow.
If a sync fails, check the target calendar before retrying because earlier workouts may already have been added.

Visible time difference with [worldtimebuddy](https://www.worldtimebuddy.com/?pl=1&lid=206,100,756135,2193733&h=206&hf=0)

## Troubleshooting
To identify the problems with any platform, logs from the users helps very much.

Gather logs from [guide below](#how-to-get-logs). And in case of TrainerRoad platform try to [record HAR file](#how-to-record-har-file). Send the files directly to me.

#### How to get logs
1. Go to Configuration
2. In General, enable Debug mode and click Save settings
3. Reproduce your issue
4. Find log file according to your system

* Linux: ~/.config/tp2intervals/logs/main.log
* MacOS: ~/Library/Logs/tp2intervals/main.log
* Windows: %USERPROFILE%\AppData\Roaming\tp2intervals\logs\main.log
* JAR: ./tp2intervals.log

Calendar sync logs include outcome counts. Debug mode also records preview counts and the first differing
field category for changed, matched workouts, without logging their names, IDs, or field values in those messages.
Debug mode stays enabled until switched off and does not enable workout JSON logging. For investigating
workout API changes, enable **Developer debug:
sanitized workout API JSON** separately in General. It turns off when the backend restarts.
It logs selected workout API requests and responses, without headers or URLs. Credentials, IDs,
free-text values and unrecognized values are redacted; selected workout metrics and schema field names remain.
Field names can themselves contain personal or sensitive data. Unusual or sensitive-looking field names
are replaced, so some field names may still be hidden. Non-JSON, malformed and bodies larger than 1 MiB
before or after sanitization are omitted. Sanitized logs are not anonymous: review them before sharing.
Logs can grow quickly; Electron rotates at 8 MiB and retains one older log, while JAR retention differs.
Disable Developer debug after reproducing the issue.

#### How to record HAR file
1. Open new tab in your browser
2. Open dev tools, check Preserve log (Firefox Cog -> Persist Logs)

   <img src="https://github.com/freekode/tp2intervals/blob/main/docs/har-1.png?raw=true" width="70%">
3. Next steps are very important, as they simulate what the app does.
   Open TrainerRoad page, open workout library, find any workout, open workout page (the page where you have chart with workout steps, description, alternatives, etc.)
4. In dev tools, click Export HAR (Firefox - Cog -> Save All as HAR). HAR files can contain credentials and personal information; review and redact them before sharing.

   <img src="https://github.com/freekode/tp2intervals/blob/main/docs/har-2.png?raw=true" width="70%">

