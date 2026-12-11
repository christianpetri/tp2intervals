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
    DUPLICATE_INTERVALS_ID: 'multiple destination workouts match this ID',
    CONFLICTING_TRAINERROAD_ID: 'TrainingPeaks and Intervals.icu have conflicting TrainerRoad IDs',
    CONFLICTING_TRAINERROAD_OCCURRENCE_ID: 'source and destination have conflicting TrainerRoad occurrence IDs',
    PROTECTED_EVENT: `destination workout needs review; check its ${sourceName} ID and workout details`,
    UNIDENTIFIED_ACTIVITY: 'stale removal was paused due to an activity without an ID (older policy)',
    UNVERIFIED_SOURCE_DELETION: 'source deletion cannot be verified; review before removing',
    COPY_ONCE_UNCERTAIN: 'copy record or identity is uncertain; review before retrying',
    COPY_ONCE_MISSING: 'previous copy was not found or is not accessible; it will not be recreated',
    COPY_ONCE_TARGET_OUTSIDE_WINDOW: `linked destination is outside the window on ${workout.outsideDate}; it will not be changed`,
    COPY_ONCE_SOURCE_OUTSIDE_WINDOW: `linked source is outside the window on ${workout.outsideDate}; it will not be changed`,
    COPY_ONCE_NOTE_UNCERTAIN: 'move note is missing, changed, or pending; review before retrying',
    COPY_ONCE_NOTE_OUTSIDE_WINDOW: `existing move note is outside the window on ${workout.outsideDate}; it will not be changed`,
    COPY_ONCE_SOURCE_DATE_CHANGED: `source date changed; the existing copy remains on ${workout.relatedDate}`,
    COPY_ONCE_DATES_DIFFER: `source and copy dates differ (copy: ${workout.relatedDate}); which one moved is unknown`,
  };
  const identities = [
    sourceId ? `${sourceName} ID: ${sourceId}` : null,
    workout.sourceEventId ? `Source TrainerRoad occurrence ID: ${workout.sourceEventId}` : null,
    workout.targetEventIds?.length ? `Destination TrainerRoad occurrence ID: ${workout.targetEventIds.join(', ')}` : null,
    workout.intervalsIds?.length ? `Intervals.icu event ID: ${workout.intervalsIds.join(', ')}` : null,
    workout.trainingPeaksIds?.length ? `TrainingPeaks workout ID: ${workout.trainingPeaksIds.join(', ')}` : null,
  ].filter(Boolean).join('; ');
  return `${workout.date}: ${workout.name}${identities ? ` (${identities})` : ''} - ${reasons[workout.reason]}`;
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
  allowCopyOnceSourceWrite?: boolean;
  unidentifiedActivityDates?: string[];
  skippedWorkouts?: SkippedSyncWorkout[];
  matchedWorkouts?: MatchedSyncWorkout[];
  sourcePlatform?: string;
  targetPlatform?: string;
  previewActions: Array<{action: string, date: string, name: string, trainerRoadId?: string | null, sourcePlatform?: string | null, sourceId?: string | null, intervalsId: string | null, trainingPeaksId?: string | null, previousDate?: string | null, targetDate?: string | null, previousNoteDate?: string | null}>;
}

@Component({
  selector: 'sync-preview-dialog',
  standalone: true,
  imports: [MatDialogTitle, MatDialogContent, MatDialogActions, MatDialogClose, MatButtonModule],
  template: `
    <h2 mat-dialog-title>Preview calendar sync</h2>
    <mat-dialog-content>
      <p>{{data.startDate}} to {{data.endDate}}</p>
      @if (hasChanges) {
        <p>Add: {{data.copied}} | Update: {{data.updated}} | Remove: {{data.removed}}@if (data.trainerRoadSyncMode === 'COPY_ONCE') { | Record existing matches: {{data.adopted ?? 0}} | Start tracking dates: {{data.trackedDates ?? 0}} | Move notes: {{data.moveNotes ?? 0}} }</p>
        <ul>
          @for (action of data.previewActions; track $index) {
            <li>{{actionLabel(action.action)}}: {{action.date}} - {{action.name}} ({{syncIdentity(action)}})@if (action.action === 'CREATE_MOVE_NOTE' || action.action === 'UPDATE_MOVE_NOTE') { (source was {{action.previousDate}}; copy remains {{action.targetDate}})@if (action.previousNoteDate) { (existing note: {{action.previousNoteDate}}) } } @else if (action.previousDate) { (moved from {{action.previousDate}}) }</li>
          }
        </ul>
      } @else {
        <p><strong>No changes planned.</strong></p>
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
      @if (hasChanges) {
        <p>If the list of actions or, in Mirror mode, the dates requiring manual review change before confirmation, sync stops and you can preview again. This check does not compare every workout detail.</p>
        <p>If sync fails, some earlier changes may already have succeeded.</p>
        @if (data.trainerRoadSyncMode === 'COPY_ONCE' && !data.allowCopyOnceSourceWrite) {
          <p>To sync, close this preview and allow Copy once to write a link marker to source workout descriptions.</p>
        }
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button [mat-dialog-close]="false" cdkFocusInitial>{{hasChanges ? 'Cancel' : 'Close'}}</button>
      @if (hasChanges) {
        <button mat-raised-button color="primary" [disabled]="data.trainerRoadSyncMode === 'COPY_ONCE' && !data.allowCopyOnceSourceWrite" [mat-dialog-close]="true">Sync workouts</button>
      }
    </mat-dialog-actions>
  `
})
export class SyncPreviewDialogComponent {
  readonly describeSkippedWorkout = describeSkippedWorkout;
  constructor(@Inject(MAT_DIALOG_DATA) public data: SyncPreview) {}

  syncIdentity(workout: {sourcePlatform?: string | null, sourceId?: string | null, trainerRoadId?: string | null}): string {
    const source = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
    return `${source} ID ${workout.sourceId ?? workout.trainerRoadId ?? ''}`;
  }

  actionLabel(action: string): string {
    if (action === 'TRACK_COPY_ONCE_DATE') return 'START TRACKING SOURCE DATE';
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
