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
* Copy whole training plan from TrainingPeaks
* Create training plan or workout folder on Intervals.icu from planned workouts on TrainingPeaks

Coach account
* Copy whole training plan and workout library from TrainingPeaks

**TrainerRoad**
* Sync planned workouts in calendar from TrainerRoad to TrainingPeaks or Intervals.icu
* Copy workouts from TrainerRoad library to Intervals
* Create training plan or workout folder on Intervals.icu from planned workouts on TrainerRoad

Automatically schedule workouts for today at a per-job interval: 3 minutes, 1 hour,
or a custom interval in whole hours and minutes, from 3 minutes to 24 hours. New TrainingPeaks ↔ Intervals.icu jobs
default to 60 minutes; TrainerRoad jobs default to 3 minutes. Existing jobs without an interval
continue to use 3 minutes.
The first run happens on the next scheduler check; subsequent runs are at least the chosen interval
after the previous attempt and may be delayed by other jobs. Failed attempts also wait for that interval.
Scheduled jobs and their last attempt persist across restarts; remove jobs using the delete button in the UI.
Deleting a job prevents a queued run from starting; a run already in progress finishes.
Legacy jobs without a sync mode must skip existing workouts or they will be paused.
For each direction, a workout type can be scheduled in only one job; different types may use separate jobs.
Existing jobs are not changed. Before adding a job, the UI warns about opposite TrainingPeaks/Intervals.icu
directions or different sources targeting the same destination; you may cancel or proceed. The warning
does not coordinate other app instances or external integrations.

For TrainingPeaks ↔ Intervals.icu, **Copy once** supports manual sync and recurring jobs.
Manual Copy once actions are bound to both previewed accounts; changing either account requires a new preview.
Source workouts are read-only by default. An optional checkbox allows adding a link marker to the
source description when creating a copy or recording an existing match; it is initially unchecked,
is cleared when changing direction or leaving Copy once, and does not add markers to previously recorded links.
When enabled for a manual sync, the preview identifies each original workout where a tracking code will be attempted.
Copy once always records the destination ID in the local database and leaves
confirmed destination workouts alone. If a recorded destination is missing or moved, it is not recreated.
For TrainingPeaks → Intervals.icu, a newly created copy also stores the TrainingPeaks workout ID
as `tp2i:v1:tp:<id>` in its Intervals.icu `external_id`. The app lists destination events in the
search window and compares their IDs; it does not look up all events directly by external ID.
A clear match may help identify an existing copy after database loss, even without a source marker.
This cannot reliably recover deleted-copy history, uncertain write outcomes, or every out-of-window copy, so the local
database is not just a cache and should be backed up.
Clearly identified existing matches can be recorded without changing the destination. Workouts deleted
before copy-once history was established cannot be recognized as previously copied.
For a one-time sync, select the source date range using the normal range controls. The destination
search extends 14 days before and after that range to detect moved copies. A matching destination outside the source range is reported, not
adopted or changed. Known linked IDs may also be looked up beyond the search range. No workouts
outside the source range are changed. A missing or inaccessible event does not prove deletion.
If a recorded link is uncertain, the preview can also show other possible destination matches found
in the search range; these are not confirmed links and require manual review.
The same possible-match warning is shown when a confirmed recorded destination is missing or inaccessible.
Unrecorded copies beyond the destination search range or in disabled calendars may not be discovered
and may be duplicated.

For TrainingPeaks → Intervals.icu, the optional move-note checkbox can add a calendar
note on the new source date after preview confirmation. The existing workout is not
moved or recreated. A newly written note records the copy's date and when it was
checked in UTC; it is a snapshot and may become stale. Notes are not refreshed just
to update the check time. If the copy is missing or inaccessible, no new note is
created. Existing notes without a check time remain unchanged until another note
update is needed. New copies and adopted matches record their source date. Existing
links created before last-date tracking require confirmation to record their current
date first; earlier moves cannot be inferred. When the source moves onto the copy's
date, confirmation records the new source date without creating a note. If a move note
already exists, it is updated to say the dates match again. Later moves are compared
with that last confirmed date. Notes are updated on later changes only when the
existing note is unchanged and inside the selected range. Missing, edited, inaccessible,
or uncertain notes are skipped for review when move notes are enabled, even if no update is needed; a failed write is kept pending and is not
retried automatically. Note tracking relies on the local database: losing it can make
previous notes unidentifiable and can cause duplicate notes after tracking is restarted.
Provider writes and concurrent user edits are not atomic.

For Intervals.icu → TrainingPeaks, move notes in TrainingPeaks are not currently
available. They are a possible future feature, pending verification of note-writing
permissions and behavior. A test write was rejected with HTTP 403; the cause is unknown.

Copy once stores pending operations in the local database before writing. An uncertain create or source
note update is skipped on future previews and requires manual review; do not blindly retry it. Account
IDs are included in the records. There is currently no built-in manual repair action for unresolved records.
Back up the database: losing it or restoring an older backup can cause
another copy. If enabled, a confirmed source marker can help identify a copy after database loss, but
cannot recover every uncertain write. The source marker write is not atomic with the destination creation
or with other edits. Separate app
instances using different databases and external integrations are not coordinated. Other sync modes,
including scheduled jobs, can still alter workouts or recreate missing ones.

To schedule Copy once, preview and confirm today's job first. Each run uses the current day in the
Intervals.icu athlete's timezone, rechecks the calendars and skips missing or uncertain copies.
Future runs may copy new workouts automatically. The job is bound to the approved calendar accounts;
if either account changes, delete and recreate the job after a new preview. The selected manual date
range does not apply. Each run searches destination workouts 14 days before and after today without
changing workouts outside today. Tracking codes on source workouts and move notes are manual only.
Before each copy or adoption, the source date is checked again; a changed or inaccessible source stops
the run. Provider checks and writes are not atomic, and earlier actions may already have succeeded.
Recurring Copy once failures show whether the source changed, a copy is pending, or another error occurred;
the affected platform and provider HTTP status are shown when available. Review the calendars and a new
preview before retrying.
Scheduled results also show the number of pending Copy once operations for the same account pair, including
operations from earlier dates, until those records are resolved.
Unrecorded copies beyond that search range or in disabled calendars may be duplicated. Back up the database.

For TrainingPeaks to Intervals.icu Mirror, future TrainingPeaks calendar coverage has not been verified.
Unverified source deletions are skipped rather than removing Intervals.icu events. Review the preview
carefully. TrainingPeaks Basic accounts may be unable to plan future workouts,
including tomorrow; Premium supports future planning.
Past-date Mirror syncs can also change or remove eligible workouts; not all completed or paired workouts
can be identified.

For TrainerRoad to Intervals.icu or TrainingPeaks, choose one of two sync behaviours:

* **Add missing only** keeps matching events and copies missing selected workouts.
* **Mirror current TR simulation** updates changed matches, leaves unchanged workouts alone and copies missing workouts.
  Stale Intervals.icu events are skipped when source deletion cannot be verified; TrainingPeaks destinations
  can still remove stale events. You must explicitly allow stale workout removal before using this mode.
  The confirmation is cleared when you leave Mirror mode or switch to another direction.

For Intervals.icu destinations, new calendar events store a versioned TrainingPeaks workout ID or
TrainerRoad planned-activity ID in `external_id`. The workout IDs remain in the description for
three-way sync; TrainerRoad planned-activity IDs are also included when available. Matches using a
stable event ID can be moved even when the previous Intervals.icu date is outside the selected range.
Legacy description-only events still match by workout ID and day; ambiguous moves and conflicting
IDs are skipped. Existing foreign `external_id` values are preserved.
TrainingPeaks destinations continue to match by TrainerRoad workout ID and day. IDs do not prove ownership.
If both sides have different TrainerRoad occurrence IDs, the TrainingPeaks match is skipped and reported;
older matches without an occurrence ID still use the workout ID and day. Skipped-event details include
available source occurrence and destination event IDs for manual review.
For Intervals.icu matches, it compares the event name, type and generated description (including workout
steps). It compares the TrainerRoad start time when present, otherwise the selected default time.
It does not compare a separately edited workout file or `workout_doc`. When neither time is set,
Mirror preserves existing Intervals event times, and new workouts have no start time in Intervals.icu.
Before updating or removing an Intervals.icu event, Mirror rechecks its ID and paired activity.
When the source has no convertible structure, it also checks the resolved event and refuses to replace
existing steps. These checks are not atomic with the write.
The API request uses `00:00` for an unset time, which Intervals.icu treats as not set; an explicitly
selected midnight is therefore indistinguishable from an unset time. A default local time can be set
for integrations such as Hexis.
For TrainingPeaks, Mirror compares the name, mapped workout type, planned duration, load, description,
converted workout structure, and TrainerRoad start time or the default when provided. If neither time
is provided, it preserves the existing planned time; new workouts have no planned time. Times are local.
Description comparison ignores line-ending changes, leading and trailing whitespace on each line, and
repeated blank lines because TrainingPeaks may normalize them.
TrainingPeaks Mirror preserves unrelated workout fields when updating and skips workouts whose planned time is missing from
the provider response or invalid, or whose non-empty structure cannot be read. It also skips workouts with
available actual activity metrics, workouts that appear completed or whose completion data is missing, and rechecks
each workout before changing it. The provider does not offer verified atomic conditional writes:
a workout completed between that check and the write could still be changed. Future writes may require
TrainingPeaks Premium.
TrainingPeaks reconciliation uses unofficial API endpoints; planned time writes, update and create
responses have not been verified against a disposable account.
TrainerRoad descriptions are copied to Intervals.icu and TrainingPeaks with an appended ID marker. If a description conflicts
with that marker, syncing fails rather than creating a workout that cannot be reliably matched.
When copying a TrainingPeaks workout with a TrainerRoad marker to Intervals.icu, both IDs share one
marker. Intervals.icu Mirror preserves the TrainingPeaks ID when updating the workout. Conflicting or
blank ID metadata is protected.
TrainingPeaks to Intervals.icu Mirror skips matches with conflicting TrainerRoad IDs and rechecks
those IDs before updating. For Intervals.icu sources, unselected types retain their identities for
stale-removal checks without requiring their workout structures to be converted.
TrainerRoad to TrainingPeaks Mirror preserves a clear existing Intervals.icu ID on updates and rejects
conflicting IDs instead of replacing them.
Calendar reconciliation validates outgoing additions and rechecks update targets during preview and before writes.
It rechecks each target again immediately before updating, but remote changes or failures can still leave
a partially applied sync. Copies
omit an old ID belonging to the destination platform, so the newly created workout receives its own identity.
It can overwrite manual edits; an ID does not prove app ownership. If both the external key and the
description marker are removed, the app cannot recognize the event and may copy the workout again.
For Intervals.icu destinations, unverified stale events are skipped for manual review rather than deleted.
For TrainingPeaks destinations, Mirror can remove stale eligible events on empty days and for unselected workout types;
other events are untouched. For all TrainerRoad calendar copies, including copies to a library,
the TrainerRoad timeline must cover the selected range. For now, TrainerRoad calendar entries with an explicitly blank title
and no workout ID are assumed to be rest days. Destination titles are not used for this assumption.
This relies on TrainerRoad's unofficial format and may change; a missing title is not treated as blank.
For Add missing and Mirror, other TrainerRoad activities without a workout ID are reported for manual review.
They do not prevent stale removal in TrainingPeaks Mirror mode. An unidentified or moved TrainerRoad workout
can therefore cause its marked TrainingPeaks counterpart to be considered stale; review the preview.
Other calendar copies stop if such activities are present, instead of silently omitting them.
Workouts with an interval whose starting power target is unavailable also stop the copy rather than
substituting 0% FTP.
When TrainerRoad provides per-second power samples, the app converts them into constant-target
steps within one FTP percentage point of each sample. Incomplete samples stop the copy. If the
provider returns no samples, the app logs a warning and uses interval targets; that fallback
cannot preserve an unknown profile. The app does not enforce a Garmin step limit, and destination
services may apply their own limits and target ranges.
For Intervals.icu destinations, reconciliation searches the calendar outside the selected range to
find existing events. A matching event can be updated or moved from outside that range. Blind copies
with duplicate checking disabled do not perform this protection.
Choose 2 days (the recommended default), 7 days,
4 weeks (all including today), or a custom range. TrainerRoad's simulated plans may change.
Manual sync previews the affected workouts and identifies existing or unchanged matches by date, name,
and TrainerRoad ID. If the action list or, in Mirror mode, the unidentified
activity dates change before confirmation, sync stops.
Scheduled jobs use the selected behaviour and removal permission, but always run for today only.
Older scheduled Mirror and legacy removal jobs cannot sync under the current policy: delete and recreate them to explicitly
accept the current removal policy. The obsolete local ownership table is left in the database but is no
longer used.
Their latest run and any warnings are displayed with the scheduled job.
Manual and scheduled calendar syncs are serialized within one application instance; do not run multiple
instances against the same calendar concurrently. This is not a per-account or cross-process queue.
Changes are not transactional: if a request fails, earlier changes may already have succeeded.

For a step-by-step endpoint and data-fidelity check, see
[Verifying calendar sync endpoints](doc/verify-sync-endpoints.md).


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
Configuration is very similar to TrainingPeaks. Copy all cookies from request `https://tpapi.trainingpeaks.com/users/v3/token` and put it on Configuration page.
The app automatically will remove redundant parts and only require cookie will remain. Follow guide below how to do that.

Cookie `SharedTrainerRoadAuth` (key and value, smth like `SharedTrainerRoadAuth=very_long_string`) is required for the app.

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
The release image example below mounts a database file; create that file on the host
before starting Compose and back it up. It is not the `/data` mount used by the
separate test image.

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

