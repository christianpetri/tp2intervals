# Verifying calendar sync endpoints

This guide covers the application API and the provider workout responses used
to verify TrainerRoad -> TrainingPeaks -> Intervals.icu and TrainerRoad ->
Intervals.icu -> TrainingPeaks. The provider APIs are unofficial and may
change. Use only accounts and data you are authorized to access.

## Safety and preparation

- Prefer disposable accounts and a test date containing only test workouts.
  Obtain permission before changing live calendars.
- Mirror can update or delete existing workouts, including workouts of
  unselected types. Preview is read-only, but execution is not transactional:
  a failure may leave earlier writes in place.
- Stop existing scheduled jobs during the test. Review their settings before
  removing them; jobs persist across backend restarts. Do not run multiple app
  instances against the same calendars concurrently.
- Opposing Mirror directions can repeatedly update each other's workouts.
  The scheduler API does not forbid them; the UI warning can be overridden.
  Do not assume a preview or an in-process lock protects against external
  changes or another backend instance.
- Record the original provider workout IDs and relevant fields before writing.
  Clean up only identified test-created workouts. A lost create response may
  require checking the provider calendar before retrying or cleaning up.
- API cookies, tokens, workout descriptions, IDs and configuration are private.
  Do not commit them, include them in reports, or run these examples while
  recording a shell transcript. Delete any local captures after use.

Run the current backend and configure the providers through the application.
The examples use PowerShell and assume the backend is at `localhost:8080`.
Choose a test date and provider workout IDs from your own account:

```powershell
$base = 'http://127.0.0.1:8080'
$day = '2026-01-01'             # Replace with the approved test date.
$trainerRoadId = '12345'        # Replace with a planned source workout ID.
$trainingPeaksId = '23456'      # Replace with the destination workout ID.
$intervalsId = '34567'          # Replace with the destination event ID.

Invoke-RestMethod "$base/actuator/health"
Invoke-RestMethod "$base/api/workout/copy-calendar-to-calendar/schedule"
```

Confirm the health response is `UP` and the scheduled-job list is empty.
An app started before a rebuild may still be running old code. Ensure the
backend under test runs the intended build.

## Read provider workout JSON

These are read-only requests. The configuration endpoint returns credentials;
keep `$config`, headers, tokens and provider responses in memory only. Do not
print the configuration or headers. The TrainingPeaks token and user calls
are needed to read the calendar API.

```powershell
$config = (Invoke-RestMethod "$base/api/configuration").config

$tr = Invoke-RestMethod "https://www.trainerroad.com/app/api/workoutdetails/$trainerRoadId" `
    -Headers @{ Cookie = $config.'trainer-road.auth-cookie' }

$token = (Invoke-RestMethod 'https://tpapi.trainingpeaks.com/users/v3/token' `
    -Headers @{ Cookie = $config.'training-peaks.auth-cookie' }).token.access_token
$tpHeaders = @{ Authorization = "Bearer $token" }
$userId = (Invoke-RestMethod 'https://tpapi.trainingpeaks.com/users/v3/user' `
    -Headers $tpHeaders).user.userId
$tp = Invoke-RestMethod "https://tpapi.trainingpeaks.com/fitness/v6/athletes/$userId/workouts/$trainingPeaksId" `
    -Headers $tpHeaders

$basic = [Convert]::ToBase64String(
    [Text.Encoding]::ASCII.GetBytes('API_KEY:' + $config.'intervals.api-key'))
$athleteId = $config.'intervals.athlete-id'
$power = [uri]::EscapeDataString($config.'intervals.power-range')
$hr = [uri]::EscapeDataString($config.'intervals.hr-range')
$pace = [uri]::EscapeDataString($config.'intervals.pace-range')
$url = "https://intervals.icu/api/v1/athlete/$athleteId/events" +
    "?oldest=$day&newest=$day&resolve=true&powerRange=$power&hrRange=$hr&paceRange=$pace"
$events = Invoke-RestMethod $url -Headers @{ Authorization = "Basic $basic" }
$matches = @($events | Where-Object { "$($_.id)" -eq $intervalsId -and $_.category -eq 'WORKOUT' })
if ($matches.Count -ne 1) { throw 'Expected exactly one Intervals workout with the chosen ID' }
$icu = $matches[0]
```

Inspect only the necessary fields; raw JSON can contain personal data:

```powershell
$details = $tr.Workout.Details
$details | Select-Object Id, WorkoutName, Duration, TSS, IsOutside
$tp | Select-Object workoutId, title, workoutTypeValueId, totalTimePlanned, tssPlanned, startTimePlanned
$icu | Select-Object id, name, type, moving_time, icu_training_load, start_date_local
```

- TrainerRoad workout details use `TSS`; some search responses use `Tss`.
  PowerShell property lookup is case-insensitive.
  Compare the details value to TrainingPeaks `tssPlanned` and Intervals
  `icu_training_load`. Intervals may calculate its load rather than receiving
  the value directly; equality must be verified, not assumed.
- TrainerRoad `Duration` is in minutes, TrainingPeaks `totalTimePlanned` is
  in hours, and Intervals `moving_time` is in seconds.
- Check date, name, planned time, type, description and markers in each
  provider. IDs appear on separate `key=value` lines after `//////////`.
  TrainingPeaks maps both indoor and outdoor cycling to the same workout
  type, so a virtual ride may become a regular ride after a round trip.
- Compare `Workout.WorkoutData` samples with TrainingPeaks `structure` and
  Intervals `workout_doc.steps`, including lengths, repetitions, power
  targets, ramps and cadence where applicable. Expand repetitions and compare
  the complete timeline, not just the number of blocks. For TrainerRoad
  per-second power samples, the current conversion aims for at most one
  percentage point of FTP error per sample; without samples that guarantee
  does not apply. Check unsupported or missing structures explicitly.
- Compare descriptions separately from generated workout instructions,
  signatures and ID markers. A successful response or matching TSS alone does
  not establish that all data survived.

Developer debug can help inspect sanitized workout request and response JSON:
enable **Developer debug: sanitized workout API JSON** in Configuration,
reproduce the test, then disable it. Headers, IDs and free text are redacted;
some bodies are omitted, so logs cannot verify marker values. Review logs
before sharing and remove local test logs when finished. See
[How to get logs](../README.md#how-to-get-logs).

## Preview and run a chain

Preview each hop immediately before executing it. The example below permits
only updates and unchanged matches; it stops if the preview includes an add,
removal or skipped workout. If a test requires any of those actions, inspect
the exact workouts and explicitly approve them before changing the guard.

```powershell
function Invoke-VerifiedSync($source, $target) {
    $request = @{
        startDate = $day
        endDate = $day
        types = @('BIKE', 'VIRTUAL_BIKE', 'MTB', 'RUN')
        skipSynced = $true
        sourcePlatform = $source
        targetPlatform = $target
        trainerRoadSyncMode = 'MIRROR'
        allowStaleRemoval = $true
    }
    $preview = Invoke-RestMethod "$base/api/workout/copy-calendar-to-calendar/preview" `
        -Method Post -ContentType 'application/json' `
        -Body ($request | ConvertTo-Json -Depth 10)
    $preview | Select-Object copied, updated, removed, alreadySynced, skipped, `
        previewActions, skippedWorkouts, unidentifiedActivityDates | Format-List
    if ($preview.copied -ne 0 -or $preview.removed -ne 0 -or $preview.skipped -ne 0) {
        throw 'Review unexpected additions, removals or skipped workouts before proceeding'
    }
    if (@($preview.unidentifiedActivityDates).Count -ne 0) {
        throw 'Review unidentified TrainerRoad activities before proceeding'
    }
    $request.expectedActions = @($preview.previewActions)
    if ($source -eq 'TRAINER_ROAD') {
        $request.expectedUnidentifiedActivityDates = @($preview.unidentifiedActivityDates)
    }
    Invoke-RestMethod "$base/api/workout/copy-calendar-to-calendar" `
        -Method Post -ContentType 'application/json' `
        -Body ($request | ConvertTo-Json -Depth 10)
}
```

Call the function one hop at a time, re-read provider JSON after each hop, and
compare the fields and structure above:

```powershell
Invoke-VerifiedSync 'TRAINER_ROAD' 'TRAINING_PEAKS'
# Re-read and inspect TrainingPeaks.
Invoke-VerifiedSync 'TRAINING_PEAKS' 'INTERVALS'
# Re-read and inspect Intervals.

Invoke-VerifiedSync 'TRAINER_ROAD' 'INTERVALS'
# Re-read and inspect Intervals.
Invoke-VerifiedSync 'INTERVALS' 'TRAINING_PEAKS'
# Re-read and inspect TrainingPeaks.
```

The expected-action check rejects a changed action list, but does not compare
every workout field and is not an atomic provider write. Report errors,
skips, unexpected updates and differences; do not treat a partially applied
sync as a success. Repeat read-only previews after the chains to see whether
they converge without further updates.

## Cleanup

Confirm any test-created workout's native ID and current contents before
deleting it using the provider's UI or API. Never delete unrelated workouts
as a shortcut. Verify the final calendars, remove test captures, clear
credentials from the shell session, disable developer debug, and restore
scheduled jobs only after reviewing their safety.
