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
  intervalsIds: string[];
  trainingPeaksIds?: string[];
  reason: 'DUPLICATE_TRAINERROAD_ID' | 'DUPLICATE_SOURCE_ID' | 'DUPLICATE_INTERVALS_ID' | 'CONFLICTING_TRAINERROAD_ID' | 'PROTECTED_EVENT' | 'UNIDENTIFIED_ACTIVITY';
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
    PROTECTED_EVENT: `destination workout needs review; check its ${sourceName} ID and workout details`,
    UNIDENTIFIED_ACTIVITY: 'stale removal was paused due to an activity without an ID (older policy)',
  };
  return `${workout.date}: ${workout.name} (${sourceName} ID: ${sourceId}) - ${reasons[workout.reason]}`;
}

export interface SyncPreview {
  trainerRoadSyncMode: 'ADD_MISSING' | 'MIRROR';
  startDate: string;
  endDate: string;
  copied: number;
  updated: number;
  removed: number;
  alreadySynced: number;
  skipped: number;
  filteredOut: number;
  unidentifiedActivityDates?: string[];
  skippedWorkouts?: SkippedSyncWorkout[];
  matchedWorkouts?: MatchedSyncWorkout[];
  sourcePlatform?: string;
  previewActions: Array<{action: string, date: string, name: string, trainerRoadId?: string | null, sourcePlatform?: string | null, sourceId?: string | null, intervalsId: string | null, trainingPeaksId?: string | null}>;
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
        <p>Add: {{data.copied}} | Update: {{data.updated}} | Remove: {{data.removed}}</p>
        <ul>
          @for (action of data.previewActions; track $index) {
            <li>{{action.action}}: {{action.date}} - {{action.name}} ({{syncIdentity(action)}})</li>
          }
        </ul>
      } @else {
        <p><strong>No changes planned.</strong></p>
      }
      @if (data.alreadySynced) {
        <p>{{data.trainerRoadSyncMode === 'ADD_MISSING' ? 'Existing matches (not checked for changes)' : 'Unchanged matches'}}: {{data.alreadySynced}}</p>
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
        @if (data.skippedWorkouts?.length) {
          <ul>
            @for (workout of data.skippedWorkouts; track $index) {
              <li>{{describeSkippedWorkout(workout)}}</li>
            }
          </ul>
        }
      }
      @if (data.unidentifiedActivityDates?.length) {
        <p><strong>TrainerRoad activities without workout IDs were found on: {{data.unidentifiedActivityDates?.join(', ')}}.</strong> Please check manually.@if (data.trainerRoadSyncMode === 'MIRROR') { Marked destination workouts may be removed even if they correspond to these activities.}</p>
      }
      @if (data.filteredOut) {
        <p>Workouts filtered out by type: {{data.filteredOut}}</p>
      }
      @if (hasChanges) {
        <p>If the list of actions or, in Mirror mode, the dates requiring manual review change before confirmation, sync stops and you can preview again. This check does not compare every workout detail.</p>
        <p>If sync fails, some earlier changes may already have succeeded.</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button [mat-dialog-close]="false" cdkFocusInitial>{{hasChanges ? 'Cancel' : 'Close'}}</button>
      @if (hasChanges) {
        <button mat-raised-button color="primary" [mat-dialog-close]="true">Sync workouts</button>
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

  get hasChanges(): boolean {
    return this.data.copied + this.data.updated + this.data.removed > 0;
  }
}
