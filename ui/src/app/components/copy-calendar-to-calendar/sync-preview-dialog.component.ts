import {Component, Inject} from '@angular/core';
import {MAT_DIALOG_DATA, MatDialogActions, MatDialogClose, MatDialogContent, MatDialogTitle} from '@angular/material/dialog';
import {MatButtonModule} from '@angular/material/button';
import {Platform} from 'infrastructure/platform';

export interface SkippedSyncWorkout {
  date: string;
  name: string;
  trainerRoadId?: string | null;
  sourcePlatform?: string | null;
  sourceId?: string | null;
  sourceEventId?: string | null;
  targetEventIds?: string[];
  intervalsIds: string[];
  trainingPeaksIds?: string[];
  outsideDate?: string | null;
  relatedDate?: string | null;
  destinationCheck?: 'NOT_FOUND_OR_INACCESSIBLE' | 'LOOKUP_FAILED' | 'MULTIPLE_MATCHES' | null;
  possibleDestinations?: Array<{id: string, date: string}>;
  reason: 'DUPLICATE_TRAINERROAD_ID' | 'DUPLICATE_SOURCE_ID' | 'DUPLICATE_INTERVALS_ID' | 'CONFLICTING_TRAINERROAD_ID' | 'CONFLICTING_TRAINERROAD_OCCURRENCE_ID' | 'PROTECTED_EVENT' | 'UNIDENTIFIED_ACTIVITY' | 'UNVERIFIED_SOURCE_DELETION' | 'COPY_ONCE_UNCERTAIN' | 'COPY_ONCE_MISSING' | 'COPY_ONCE_TARGET_OUTSIDE_WINDOW' | 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW' | 'COPY_ONCE_NOTE_UNCERTAIN' | 'COPY_ONCE_NOTE_OUTSIDE_WINDOW' | 'COPY_ONCE_SOURCE_DATE_CHANGED' | 'COPY_ONCE_DATES_DIFFER';
}

export interface MatchedSyncWorkout {
  date: string;
  name: string;
  trainerRoadId?: string | null;
  sourcePlatform?: string | null;
  sourceId?: string | null;
}

export function describeSkippedWorkout(workout: SkippedSyncWorkout): string {
  const sourceName = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
  const sourceId = workout.sourceId ?? workout.trainerRoadId ?? '';
  const reasons: Record<SkippedSyncWorkout['reason'], string> = {
    DUPLICATE_TRAINERROAD_ID: 'duplicate TrainerRoad ID on this day',
    DUPLICATE_SOURCE_ID: 'duplicate source ID on this day',
    DUPLICATE_INTERVALS_ID: 'multiple destination workouts match the same identity; skipped for manual review',
    CONFLICTING_TRAINERROAD_ID: 'TrainingPeaks and Intervals.icu have conflicting TrainerRoad IDs',
    CONFLICTING_TRAINERROAD_OCCURRENCE_ID: 'source and destination have conflicting TrainerRoad occurrence IDs',
    PROTECTED_EVENT: `destination workout needs review; check its ${sourceName} ID and workout details`,
    UNIDENTIFIED_ACTIVITY: 'stale removal was paused due to an activity without an ID (older policy)',
    UNVERIFIED_SOURCE_DELETION: 'source deletion cannot be verified; review before removing',
    COPY_ONCE_UNCERTAIN: workout.relatedDate
      ? `recorded destination event found on ${workout.relatedDate}, but its link is uncertain; review before retrying`
      : workout.destinationCheck === 'NOT_FOUND_OR_INACCESSIBLE'
        ? 'recorded destination was not found or is not accessible; the copy link is also uncertain; review before retrying'
        : workout.destinationCheck === 'LOOKUP_FAILED'
          ? 'could not check the recorded destination; its location is unknown; review before retrying'
          : workout.destinationCheck === 'MULTIPLE_MATCHES'
            ? 'multiple events match the recorded destination ID; its location is uncertain; review before retrying'
            : 'copy record or identity is uncertain; its location is not confirmed; review before retrying',
    COPY_ONCE_MISSING: 'recorded copy was not found or is not accessible; deletion cannot be confirmed and it will not be recreated',
    COPY_ONCE_TARGET_OUTSIDE_WINDOW: `linked copy is currently on ${workout.outsideDate}, outside the selected source range; it will not be changed`,
    COPY_ONCE_SOURCE_OUTSIDE_WINDOW: `linked source is currently on ${workout.outsideDate}, outside the selected source range; it will not be changed`,
    COPY_ONCE_NOTE_UNCERTAIN: 'move note is missing, changed, or pending; review before retrying',
    COPY_ONCE_NOTE_OUTSIDE_WINDOW: `existing move note is outside the window on ${workout.outsideDate}; it will not be changed`,
    COPY_ONCE_SOURCE_DATE_CHANGED: `source date changed; the linked copy is currently on ${workout.relatedDate} and will not be changed`,
    COPY_ONCE_DATES_DIFFER: `source and copy dates differ; the linked copy is currently on ${workout.relatedDate} and will not be changed`,
  };
  const identities = [
    sourceId ? `${sourceName} ID: ${sourceId}` : null,
    workout.sourceEventId ? `Source TrainerRoad occurrence ID: ${workout.sourceEventId}` : null,
    workout.targetEventIds?.length ? `Destination TrainerRoad occurrence ID: ${workout.targetEventIds.join(', ')}` : null,
    workout.intervalsIds?.length ? `Intervals.icu event ID: ${workout.intervalsIds.join(', ')}` : null,
    workout.trainingPeaksIds?.length ? `TrainingPeaks workout ID: ${workout.trainingPeaksIds.join(', ')}` : null,
  ].filter(Boolean).join('; ');
  const possibleDestinations = workout.possibleDestinations?.length
    ? `; other possible destination matches (not confirmed): ${workout.possibleDestinations.map(candidate => `ID ${candidate.id} on ${candidate.date}`).join(', ')}`
    : '';
  return `${workout.date}: ${workout.name}${identities ? ` (${identities})` : ''} - ${reasons[workout.reason]}${possibleDestinations}`;
}

export interface SyncPreview {
  trainerRoadSyncMode: 'ADD_MISSING' | 'MIRROR' | 'COPY_ONCE';
  startDate: string;
  endDate: string;
  copied: number;
  updated: number;
  removed: number;
  alreadySynced: number;
  skipped: number;
  filteredOut: number;
  adopted?: number;
  trackedDates?: number;
  moveNotes?: number;
  unidentifiedActivityDates?: string[];
  skippedWorkouts?: SkippedSyncWorkout[];
  matchedWorkouts?: MatchedSyncWorkout[];
  sourcePlatform?: string;
  targetPlatform?: string;
  scheduling?: boolean;
  scheduleTimezone?: string;
  allowCopyOnceSourceWrite?: boolean;
  previewActions: Array<{action: string, date: string, name: string, trainerRoadId?: string | null, sourcePlatform?: string | null, sourceId?: string | null, intervalsId: string | null, trainingPeaksId?: string | null, previousDate?: string | null, targetDate?: string | null, previousNoteDate?: string | null}>;
}

@Component({
  selector: 'sync-preview-dialog',
  standalone: true,
  imports: [MatDialogTitle, MatDialogContent, MatDialogActions, MatDialogClose, MatButtonModule],
  template: `
    <h2 mat-dialog-title>{{data.scheduling ? 'Preview recurring Copy once' : 'Preview calendar sync'}}</h2>
    <mat-dialog-content>
      <p>{{data.startDate}} to {{data.endDate}}</p>
      @if (data.scheduling) {
        <p>Creating this job does not sync now. Each run checks today in {{data.scheduleTimezone}}, including new workouts, until you delete the job. Missing and uncertain copies are skipped. Tracking codes and move notes are manual only.</p>
        <p>The destination is searched 14 days before and after today. Unrecorded copies beyond that search or in disabled calendars may be duplicated. Back up your app data.</p>
      }
      @if (hasChanges) {
        <p>Add: {{data.copied}} | Update: {{data.updated}} | Remove: {{data.removed}}@if (data.trainerRoadSyncMode === 'COPY_ONCE') { | Record existing matches: {{data.adopted ?? 0}} | Track workout dates locally: {{data.trackedDates ?? 0}} | Move notes: {{data.moveNotes ?? 0}} }</p>
        @if (data.trainerRoadSyncMode === 'COPY_ONCE' && (data.trackedDates ?? 0) > 0) {
          <p>Workout date tracking saves the current TrainingPeaks date in this app's local history to detect later moves for optional move notes. Date tracking does not change either workout. When tracking starts, earlier moves cannot be detected.</p>
        }
        <ul>
          @for (action of data.previewActions; track $index) {
            <li>{{actionLabel(action.action, action.previousDate)}}: {{action.date}} - {{action.name}} ({{syncIdentity(action)}})@if (action.action === 'CREATE_MOVE_NOTE' || action.action === 'UPDATE_MOVE_NOTE') { (previously recorded source date: {{action.previousDate}}; copy currently on {{action.targetDate}})@if (action.previousNoteDate) { (existing note: {{action.previousNoteDate}}) } } @else if (action.action === 'TRACK_COPY_ONCE_DATE' && action.previousDate) { (previously recorded date: {{action.previousDate}}) } @else if (action.action === 'ADOPT' && action.previousDate) { (existing destination is on {{action.previousDate}}; it will not be changed) } @else if (action.previousDate) { (moved from {{action.previousDate}}) }@if (data.trainerRoadSyncMode === 'COPY_ONCE' && !data.scheduling && data.allowCopyOnceSourceWrite && (action.action === 'ADD' || action.action === 'ADOPT')) { (will attempt to add a tracking code to the original {{sourceTitle}} workout) }</li>
          }
        </ul>
      } @else {
        <p><strong>{{data.scheduling ? 'No changes planned today.' : 'No changes planned.'}}</strong></p>
      }
      @if (data.alreadySynced) {
        <p>{{data.trainerRoadSyncMode === 'ADD_MISSING' ? 'Existing matches (not checked for changes)' : data.trainerRoadSyncMode === 'COPY_ONCE' ? 'Previously copied' : 'Unchanged matches'}}: {{data.alreadySynced}}</p>
        @if (data.matchedWorkouts?.length) {
          <ul>
            @for (workout of data.matchedWorkouts; track $index) {
              <li>{{workout.date}} - {{workout.name}} ({{syncIdentity(workout)}})</li>
            }
          </ul>
        }
      }
      @if (data.skipped) {
        <p><strong>{{data.skipped}} {{data.skipped === 1 ? 'entry was' : 'entries were'}} skipped.</strong> Please review manually.</p>
        @if (outsideWindowWorkouts.length) {
          <p><strong>Outside window</strong></p>
          <ul>
            @for (workout of outsideWindowWorkouts; track $index) {
              <li>{{describeSkippedWorkout(workout)}}</li>
            }
          </ul>
        }
        @if (otherSkippedWorkouts.length) {
          <ul>
            @for (workout of otherSkippedWorkouts; track $index) {
              <li>{{describeSkippedWorkout(workout)}}</li>
            }
          </ul>
        }
      }
      @if (data.unidentifiedActivityDates?.length) {
        <p><strong>TrainerRoad activities without workout IDs were found on: {{data.unidentifiedActivityDates?.join(', ')}}.</strong> Please check manually.@if (data.trainerRoadSyncMode === 'MIRROR' && data.targetPlatform !== 'INTERVALS') { Marked destination workouts may be removed even if they correspond to these activities.}</p>
      }
      @if (data.filteredOut) {
        <p>Workouts filtered out by type: {{data.filteredOut}}</p>
      }
      @if (hasChanges && !data.scheduling) {
        <p>If the list of actions or, in Mirror mode, the dates requiring manual review change before confirmation, sync stops and you can preview again. This check does not compare every workout detail.</p>
        <p>If sync fails, some earlier changes may already have succeeded.</p>
      }
      @if (data.scheduling) {
        <p>If today's preview or calendar accounts change before confirmation, preview again. Future runs check the calendars again and may copy new workouts automatically.</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button [mat-dialog-close]="false" cdkFocusInitial>{{hasChanges || data.scheduling ? 'Cancel' : 'Close'}}</button>
      @if (hasChanges || data.scheduling) {
        <button mat-raised-button color="primary" [mat-dialog-close]="true">{{data.scheduling ? 'Create recurring job' : 'Sync workouts'}}</button>
      }
    </mat-dialog-actions>
  `
})
export class SyncPreviewDialogComponent {
  readonly describeSkippedWorkout = describeSkippedWorkout;
  constructor(@Inject(MAT_DIALOG_DATA) public data: SyncPreview) {}

  get sourceTitle(): string {
    return Platform.getTitle(this.data.sourcePlatform) ?? 'source';
  }

  syncIdentity(workout: {sourcePlatform?: string | null, sourceId?: string | null, trainerRoadId?: string | null}): string {
    const source = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
    return `${source} ID ${workout.sourceId ?? workout.trainerRoadId ?? ''}`;
  }

  actionLabel(action: string, previousDate?: string | null): string {
    if (action === 'ADOPT') return 'RECORD EXISTING MATCH';
    if (action === 'TRACK_COPY_ONCE_DATE') return previousDate ? 'UPDATE TRACKED WORKOUT DATE' : 'START TRACKING WORKOUT DATE';
    if (action === 'CREATE_MOVE_NOTE') return 'ADD INTERVALS.ICU NOTE';
    if (action === 'UPDATE_MOVE_NOTE') return 'UPDATE INTERVALS.ICU NOTE';
    return action;
  }

  get hasChanges(): boolean {
    return this.data.copied + this.data.updated + this.data.removed + (this.data.adopted ?? 0) +
      (this.data.trackedDates ?? 0) + (this.data.moveNotes ?? 0) > 0;
  }

  get outsideWindowWorkouts(): SkippedSyncWorkout[] {
    return (this.data.skippedWorkouts ?? []).filter(workout =>
      workout.reason === 'COPY_ONCE_TARGET_OUTSIDE_WINDOW' || workout.reason === 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW' ||
      workout.reason === 'COPY_ONCE_NOTE_OUTSIDE_WINDOW');
  }

  get otherSkippedWorkouts(): SkippedSyncWorkout[] {
    return (this.data.skippedWorkouts ?? []).filter(workout =>
      workout.reason !== 'COPY_ONCE_TARGET_OUTSIDE_WINDOW' && workout.reason !== 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW' &&
      workout.reason !== 'COPY_ONCE_NOTE_OUTSIDE_WINDOW');
  }
}
