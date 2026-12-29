# Calendar sync

Calendar sync copies workouts between connected services. Choose the behaviour
for each direction deliberately: matching an event does not prove that this app
owns it, and other apps or people may also change either calendar.

## Contents

- [Choose a behaviour](#choose-a-behaviour)
- [Recommended workflow](#recommended-workflow)
- [Add missing](#add-missing)
- [Recurring jobs](#recurring-jobs)
- [Copy once](#copy-once)
  - [Move notes](#move-notes)
  - [Recovery and limitations](#recovery-and-limitations)
  - [Scheduled copy once](#scheduled-copy-once)
- [Mirror](#mirror)
  - [Matching and updates](#matching-and-updates)
  - [Removals and TrainerRoad data](#removals-and-trainerroad-data)
  - [Preview and scheduling](#preview-and-scheduling)

## Choose a behaviour

| Behaviour | Existing match | Missing copy | Moved workout |
| --- | --- | --- | --- |
| **Add missing** (default) | Left unchanged, even if its content differs. | May be created again when no match is found. | A clear match can be left alone even on another date, subject to the search and matching limits below. |
| **Copy new (preserve edits)** / Copy once (TrainingPeaks ↔ Intervals.icu) | A confirmed copy is left unchanged. | A recorded missing or inaccessible copy is skipped for review. An unrecorded copy may still be duplicated. | The copy is not moved. A manual TrainingPeaks → Intervals.icu sync can optionally add a note. |
| **Mirror** | An eligible changed match can be updated, overwriting manual edits. | A missing workout can be added; eligible stale workouts may be removed, depending on the destination. | A clear stable-ID match can be moved; ambiguous matches are skipped. |

These are not guarantees against duplicates or lost edits. Availability and
matching vary by direction. In particular, Copy once does **not** implement
automatic moves of unperformed workouts; the move note is a manual-sync aid,
not a move. Mirror may change workouts and cannot identify every completed
workout, so review it carefully rather than treating it as a safe substitute.

## Recommended workflow

1. Back up the app database and use a separate test database when trying a new
   build. Protect the app from untrusted access.
2. Select the direction, workout types, dates, and behaviour. Start with a
   small range and review the preview, including skipped items and date
   mismatches, before confirming a manual sync.
3. If a workout is missing or a write is uncertain, inspect both calendars
   before retrying. Absence from a search is not proof of deletion. Changes
   are not transactional: earlier actions may have succeeded.
4. Create recurring jobs only after reviewing their behaviour. They run for
   today, not the manual date range, and continue until deleted. Back up the
   database regularly, especially when using Copy once.

## Add missing

Add missing copies selected workouts without a recognized destination match.
It leaves existing matches unchanged and removes nothing. It can recreate a
deleted copy, but it can also create another copy if an existing event is not
found; it does not verify that a missing event was deleted.
In a manual preview, additions are selected by default; deselect unwanted workouts
or use Select none and choose specific workouts. This selection applies only to
that manual sync; scheduled jobs continue to add all unmatched workouts.

For TrainingPeaks → Intervals.icu, new events carry the TrainingPeaks workout
ID in `external_id`. The app requests events both inside the selected range
and across a broad date range, then compares IDs and compatible metadata
locally. A clear match returned on another date is left alone. This is not a
direct external-ID lookup; provider result coverage and completeness across
the broad request are not verified. Missing identifiers, inaccessible events,
or incomplete results can still prevent a match. Ambiguous matches are skipped
for review.
New Add missing events use `tp2i:v1:tp:<workout-id>`, the same ID format as
Copy once and Mirror. Older raw TrainingPeaks IDs are also recognized. Multiple
matches are skipped for review; existing IDs are not automatically rewritten.
Mirror will not update a raw numeric ID unless the event description also has a
clear matching TrainingPeaks ID. A raw ID could belong to another integration.

For Intervals.icu → TrainingPeaks Add missing and Mirror, an Intervals workout
that references a TrainingPeaks workout but has no confirmed reverse link is
skipped for review, even if the referenced workout is missing or outside the
selected range. This avoids copying an original back to its own calendar;
it also means that such a missing workout is not automatically recreated.
Mirror does not remove a TrainingPeaks workout referenced by an Intervals source
when the reverse identities disagree.

## Recurring jobs

Scheduled jobs use the timezone in Configuration under General when set (for
example, `Europe/Zurich`, including daylight-saving changes). With the field
blank, jobs involving Intervals.icu detect its athlete timezone. Other jobs use
the server timezone. If detection fails, regular jobs log a warning and use the
server timezone; Copy once jobs fail instead. Changing the timezone can change
which calendar date is synced near midnight.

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

## Copy once

For TrainingPeaks ↔ Intervals.icu, **Copy once** supports manual sync and recurring jobs.
Manual Copy once actions are bound to both previewed accounts; changing either account requires a new preview.
Source workouts are read-only by default. An optional checkbox allows adding a link marker to the
source description when creating a copy or recording an existing match; it is initially unchecked,
is cleared when changing direction or leaving Copy once, and does not add markers to previously recorded links.
When enabled for a manual sync, the preview identifies each original workout where a tracking code will be attempted.
Copy once stores account-scoped destination IDs in the local database. A recorded copy that is absent
from the list is checked by ID when possible and is not automatically recreated. A conflicting match
or an unresolved write is skipped for review; the original record is preserved. For TrainingPeaks →
Intervals.icu, matching events use `tp2i:v1:tp:<workout-id>` or an older raw TrainingPeaks workout ID
in `external_id`. New copies use the prefixed ID. Multiple matches are skipped.
Description-only markers and source tracking codes are treated as possible links requiring review,
not proof that a copy exists. Some older copies lack recognizable identifiers and can still be duplicated.
When a TrainingPeaks source tracking code and a prefixed Intervals.icu external ID identify the
same event and account, the preview can offer to record that link locally. The app rechecks both
calendars before recording it; conflicting local records are skipped for review. The preview labels
this action **Record verified copy link**. A prefixed external ID alone does not identify the
TrainingPeaks account and is not recorded automatically.
For a one-time sync, select the source date range using the normal range controls. The destination
search extends the configured lookback before the selected start and lookahead after the selected end.
Both values default to 90 days and can be set independently from 1 to 365 in the Copy once options.
The list endpoint does not filter by `external_id`; the app lists WORKOUT events in that range and
compares IDs client-side. A match is skipped regardless of date or local history. If its date differs
from the TrainingPeaks workout, the preview shows the mismatch for manual review and does not move or
update the Intervals.icu event. A workout with no recorded link or identifiable candidate may be copied.
Unrecorded copies outside the search window may therefore be duplicated.
This window is independent of the selected source range. No workouts outside the source range are copied.

### Move notes

For TrainingPeaks → Intervals.icu, the optional move-note checkbox under **Advanced options** is off by default and can add a calendar
note on the new source date after preview confirmation. The existing workout is not
moved or recreated. A newly written note records the copy's date and when it was
checked in UTC; it is a snapshot and may become stale. Notes are not refreshed just
to update the check time. If the copy is missing or inaccessible, no new note is
created. Existing notes without a check time remain unchanged until another note
update is needed. New copies and adopted matches record their source date. Existing
links created before last-date tracking require confirmation to record their current
date first; earlier moves cannot be inferred. An unrecorded match must meet the verified-link
requirements above before move-note tracking can record it; otherwise it is skipped for review.
When the source moves onto the copy's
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

### Recovery and limitations

Copy once stores pending operations in the local database before writing. An uncertain create or source
note update is skipped on future previews and requires manual review; do not blindly retry it. Account
IDs are included in the records. There is currently no built-in manual repair action for unresolved records.
When a move note is pending, it remains visible for review even if the matching destination changes.
If no destination match is found, the pending note also blocks a new copy until it is reviewed.
Back up the database: losing it or restoring an older backup can cause
another copy. For Intervals.icu → TrainingPeaks, a confirmed source marker can help identify a copy
after database loss, but cannot recover every uncertain write. For TrainingPeaks → Intervals.icu,
a source marker without a matching external ID is flagged for review, not trusted as a confirmed link.
The source marker write is not atomic with the destination creation
or with other edits. Separate app
instances using different databases and external integrations are not coordinated. Other sync modes,
including scheduled jobs, can still alter workouts or recreate missing ones.

### Scheduled copy once

To schedule Copy once, preview and confirm today's job first. Each run uses the configured timezone,
or the Intervals.icu athlete's timezone when no override is set, and rechecks the calendars.
Uncertain writes are skipped for review.
Recorded missing or inaccessible copies are skipped in both directions.
Existing Copy once jobs approved under the old behavior are paused; delete and recreate each job
after reviewing a fresh preview.
Future runs may copy new workouts automatically. The job is bound to the approved calendar accounts;
if either account changes, delete and recreate the job after a new preview. The selected manual date
range does not apply. For TrainingPeaks → Intervals.icu, each run searches using the configured
lookback/lookahead around today (90 days each by default, configurable from 1 to 365); outside this
window a workout may be copied again. Other directions retain their existing 14-day search. Tracking
codes on source workouts and move notes are manual only.
Before each copy or adoption, the source date is checked again; a changed or inaccessible source stops
the run. Provider checks and writes are not atomic, and earlier actions may already have succeeded.
Recurring Copy once failures show whether the source changed, a copy is pending, or another error occurred;
the affected platform and provider HTTP status are shown when available. Review the calendars and a new
preview before retrying.
Scheduled results also show the number of pending Copy once operations for the same account pair, including
operations from earlier dates, until those records are resolved.
Unrecorded copies beyond that search range or in disabled calendars may be duplicated. Back up the database.

## Mirror

For TrainingPeaks to Intervals.icu Mirror, future TrainingPeaks calendar coverage has not been verified.
Unverified source deletions are skipped rather than removing Intervals.icu events. Review the preview
carefully. TrainingPeaks Basic accounts may be unable to plan future workouts,
including tomorrow; Premium supports future planning.
Past-date Mirror syncs can also change or remove eligible workouts; not all completed or paired workouts
can be identified.

For TrainerRoad to Intervals.icu or TrainingPeaks, **Mirror current TR simulation**
updates changed matches, leaves unchanged workouts alone and copies missing
workouts. Stale Intervals.icu events are skipped when source deletion cannot be
verified; TrainingPeaks destinations can still remove stale events. You must
explicitly accept the Mirror risks before using this mode. The confirmation is
cleared when you leave Mirror mode or switch to another direction.

### Matching and updates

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
TrainingPeaks reconciliation uses unofficial API endpoints. One minimal direct-API test on a Premium
account created, read back and deleted a simple 15-minute workout with a planned noon start; the
planned date, time and duration were retained. This did not test updates, structured workout data,
planned metrics or the application sync flow. In one limited direct-API test on a
Basic account, test workouts for yesterday, today, tomorrow and eight days earlier were created,
updated and deleted; creation two days ahead returned HTTP 402. This did not test the full sync,
the midnight cutoff, completed workouts or other accounts. Separate single-workout Add missing
syncs in each direction with an Intervals.icu test account succeeded and did not propose additions
on repeat previews. Both directions were repeated after the workout-list migration to v7 using
one disposable swim workout per direction, with exact-add previews and verified cleanup. Mirror and
scheduling were not covered by those tests.
Do not rely on tomorrow being accepted.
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

### Removals and TrainerRoad data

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

### Preview and scheduling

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
Waiting requests are not a durable or first-in-first-out queue. If another sync changes an approved
manual preview while it waits, that request stops with a conflict; preview and confirm again before
retrying. The API reports this as HTTP 409.
Changes are not transactional: if a request fails, earlier changes may already have succeeded.

For a step-by-step endpoint and data-fidelity check, see
[Verifying calendar sync endpoints](verify-sync-endpoints.md).
