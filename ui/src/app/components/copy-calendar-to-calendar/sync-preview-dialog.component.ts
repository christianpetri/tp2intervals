import {Component, Inject} from '@angular/core';
import {MAT_DIALOG_DATA, MatDialogActions, MatDialogClose, MatDialogContent, MatDialogTitle} from '@angular/material/dialog';
import {MatButtonModule} from '@angular/material/button';
import {MatCheckboxModule} from '@angular/material/checkbox';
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
  reason: 'DUPLICATE_TRAINERROAD_ID' | 'DUPLICATE_SOURCE_ID' | 'DUPLICATE_INTERVALS_ID' | 'CONFLICTING_TRAINERROAD_ID' | 'CONFLICTING_TRAINERROAD_OCCURRENCE_ID' | 'PROTECTED_EVENT' | 'REFERENCED_TRAININGPEAKS_WORKOUT' | 'UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID' | 'UNIDENTIFIED_ACTIVITY' | 'UNVERIFIED_SOURCE_DELETION' | 'COPY_ONCE_UNCERTAIN' | 'COPY_ONCE_MISSING' | 'COPY_ONCE_TARGET_OUTSIDE_WINDOW' | 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW' | 'COPY_ONCE_NOTE_UNCERTAIN' | 'COPY_ONCE_NOTE_OUTSIDE_WINDOW' | 'COPY_ONCE_SOURCE_DATE_CHANGED' | 'COPY_ONCE_DATES_DIFFER' | 'COPY_ONCE_INVALID_SOURCE_ID';
}

export interface MatchedSyncWorkout {
  date: string;
  name: string;
  trainerRoadId?: string | null;
  sourcePlatform?: string | null;
  sourceId?: string | null;
  intervalsId?: string | null;
  targetDate?: string | null;
}

export function describeSkippedIdentity(workout: SkippedSyncWorkout): string {
  const sourceName = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
  const sourceId = workout.sourceId ?? workout.trainerRoadId ?? '';
  const trainingPeaksIds = workout.trainingPeaksIds?.filter(id =>
    workout.sourcePlatform !== 'TRAINING_PEAKS' || id !== sourceId);
  return [
    sourceId ? `${sourceName} ID: ${sourceId}` : null,
    workout.sourceEventId ? `Source TrainerRoad occurrence ID: ${workout.sourceEventId}` : null,
    workout.targetEventIds?.length ? `Destination TrainerRoad occurrence ID: ${workout.targetEventIds.join(', ')}` : null,
    workout.intervalsIds?.length ? `Intervals.icu event ID: ${workout.intervalsIds.join(', ')}` : null,
    trainingPeaksIds?.length ? `TrainingPeaks workout ID: ${trainingPeaksIds.join(', ')}` : null,
  ].filter(Boolean).join('; ');
}

export function describeSkippedReason(workout: SkippedSyncWorkout): string {
  const sourceName = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
  const reasons: Record<SkippedSyncWorkout['reason'], string> = {
    DUPLICATE_TRAINERROAD_ID: 'duplicate TrainerRoad ID on this day',
    DUPLICATE_SOURCE_ID: 'duplicate source ID on this day',
    DUPLICATE_INTERVALS_ID: 'multiple destination workouts match the same identity; skipped for manual review',
    CONFLICTING_TRAINERROAD_ID: 'TrainingPeaks and Intervals.icu have conflicting TrainerRoad IDs',
    CONFLICTING_TRAINERROAD_OCCURRENCE_ID: 'source and destination have conflicting TrainerRoad occurrence IDs',
    PROTECTED_EVENT: `destination workout needs review; check its ${sourceName} ID and workout details`,
    REFERENCED_TRAININGPEAKS_WORKOUT: 'Intervals.icu references a TrainingPeaks workout without a confirmed reverse link; review before copying',
    UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID: 'raw external ID has no matching TrainingPeaks description marker; Mirror will not update it until reviewed',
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
            : 'copy record or identity is uncertain; review before retrying',
    COPY_ONCE_MISSING: 'recorded copy was not found or is not accessible; deletion cannot be confirmed and it will not be recreated',
    COPY_ONCE_TARGET_OUTSIDE_WINDOW: 'linked destination is outside the selected source range; it will not be changed',
    COPY_ONCE_SOURCE_OUTSIDE_WINDOW: 'linked source is outside the selected range; it will not be changed',
    COPY_ONCE_NOTE_UNCERTAIN: 'move note is missing, changed, or pending; review before retrying. A pending note may also block a new copy.',
    COPY_ONCE_NOTE_OUTSIDE_WINDOW: `existing move note is outside the window on ${workout.outsideDate}; it will not be changed`,
    COPY_ONCE_SOURCE_DATE_CHANGED: 'source date changed since it was last confirmed; the destination will not be changed',
    COPY_ONCE_DATES_DIFFER: 'source and destination dates differ; neither workout will be changed',
    COPY_ONCE_INVALID_SOURCE_ID: 'TrainingPeaks workout ID is invalid; the workout was not copied',
  };
  const possibleDestinations = workout.possibleDestinations?.length
    ? `; other possible destination matches (not confirmed): ${workout.possibleDestinations.map(candidate => `ID ${candidate.id} on ${candidate.date}`).join(', ')}`
    : '';
  return `${reasons[workout.reason]}${possibleDestinations}`;
}

export function describeSkippedWorkout(workout: SkippedSyncWorkout): string {
  const identities = describeSkippedIdentity(workout);
  const reason = describeSkippedReason(workout);
  const dateDetail = workout.reason === 'COPY_ONCE_TARGET_OUTSIDE_WINDOW'
    ? `; linked destination date: ${workout.outsideDate ?? 'unknown'}`
    : workout.reason === 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW'
      ? `; linked source date: ${workout.outsideDate ?? 'unknown'}`
      : workout.reason === 'COPY_ONCE_DATES_DIFFER' || workout.reason === 'COPY_ONCE_SOURCE_DATE_CHANGED'
        ? `; linked destination date: ${workout.relatedDate ?? 'unknown'}`
        : '';
  return `${workout.date}: ${workout.name}${identities ? ` (${identities})` : ''} - ${reason}${dateDetail}`;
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
  feedScheduling?: boolean;
  scheduleTimezone?: string;
  allowCopyOnceSourceWrite?: boolean;
  copyOnceLookbackDays?: number;
  copyOnceLookaheadDays?: number;
  trainingPeaksWarning?: string | null;
  previewActions: Array<{action: string, date: string, name: string, trainerRoadId?: string | null, sourcePlatform?: string | null, sourceId?: string | null, intervalsId: string | null, trainingPeaksId?: string | null, previousDate?: string | null, targetDate?: string | null, previousNoteDate?: string | null, recordsCopyOnceLink?: boolean}>;
}

@Component({
  selector: 'sync-preview-dialog',
  standalone: true,
  imports: [MatDialogTitle, MatDialogContent, MatDialogActions, MatDialogClose, MatButtonModule, MatCheckboxModule],
  styles: [`
    .preview-summary {
      display: flex;
      flex-wrap: wrap;
      gap: .5rem 1rem;
      margin: .75rem 0 1rem;
      font-weight: 600;
    }

    .preview-list {
      display: grid;
      gap: .5rem;
      list-style: none;
      margin: .5rem 0 1rem;
      padding: 0;
    }

    .preview-action,
    .preview-skipped {
      min-width: 0;
      overflow-wrap: anywhere;
      padding: .65rem .75rem;
      border-left: 3px solid rgba(0, 0, 0, .28);
      background: rgba(0, 0, 0, .035);
    }

    .preview-action-heading {
      display: flex;
      flex-wrap: wrap;
      gap: .25rem .6rem;
      align-items: baseline;
    }

    .preview-action-label,
    .preview-skipped-name {
      font-weight: 600;
    }

    .preview-action-detail,
    .preview-skipped-detail {
      margin: .2rem 0 0;
      font-size: .9em;
      overflow-wrap: anywhere;
    }

    .preview-skipped {
      border-left-color: #b26a00;
    }

    .preview-note {
      padding: .65rem .75rem;
      border-left: 3px solid #b26a00;
      background: rgba(178, 106, 0, .08);
    }
  `],
  template: `
    <h2 mat-dialog-title>{{data.feedScheduling ? 'Preview recurring calendar sync' : data.scheduling ? 'Preview recurring Copy once' : 'Preview calendar sync'}}</h2>
    <mat-dialog-content>
      <p>{{data.startDate}} to {{data.endDate}}</p>
      @if (data.trainingPeaksWarning) {
        <p class="preview-note">{{data.trainingPeaksWarning}}</p>
      }
      @if (data.scheduling) {
        <p>Creating this job does not sync now. Each run checks today in {{data.scheduleTimezone}}, including new workouts, until you delete the job. Known missing and uncertain copies are skipped. Unrecorded copies may still be duplicated. Tracking codes and move notes are manual only.</p>
      }
      @if (data.feedScheduling) {
        <p>Creating this job schedules today's sync. Each run checks the calendar again, so later changes may differ from this preview.</p>
      }
      @if (data.trainerRoadSyncMode === 'COPY_ONCE') {
        <p>{{copyOnceSearchDescription}} Unrecorded copies outside this search window may be copied again.</p>
      }
      @if (data.skipped) {
        <p class="preview-note"><strong>{{data.skipped}} {{data.skipped === 1 ? 'entry was' : 'entries were'}} skipped — review manually.</strong> See details below.</p>
      }
      @if (hasChanges) {
        <div class="preview-summary" aria-label="Planned changes">
          @if (data.copied) { <span>{{isAddSelection ? selectedAddCount + ' of ' + data.copied + ' selected to add' : isTrainingPeaksToIntervalsCopyOnce ? 'Ready to copy: ' + data.copied : data.copied + ' ' + (data.copied === 1 ? 'workout' : 'workouts') + ' to add'}}</span> }
          @if (data.updated) { <span>{{data.updated}} {{data.updated === 1 ? 'workout' : 'workouts'}} to update</span> }
          @if (data.removed) { <span>{{data.removed}} {{data.removed === 1 ? 'workout' : 'workouts'}} to remove</span> }
          @if (data.adopted) { <span>{{data.adopted}} existing {{data.adopted === 1 ? 'match' : 'matches'}} to record</span> }
          @if (data.trackedDates) { <span>{{data.trackedDates}} local history {{data.trackedDates === 1 ? 'change' : 'changes'}}</span> }
          @if (data.moveNotes) { <span>{{data.moveNotes}} {{data.moveNotes === 1 ? 'move note' : 'move notes'}} to add or update</span> }
        </div>
        @if (trackingCodeWillBeAttempted) {
          <p class="preview-note">† The app will try to add a visible tracking code to each marked original {{sourceTitle}} workout. This may fail.</p>
        }
        @if (data.trainerRoadSyncMode === 'COPY_ONCE' && (data.trackedDates ?? 0) > 0) {
          <p class="preview-note">Date tracking is saved only in this app's local history; it does not change either workout. Earlier moves cannot be detected.</p>
        }
        @if (hasLinksToRecord) {
          <p class="preview-note">Recording a verified copy link saves the existing destination and its source date in this app's local history.</p>
        }
        @if (data.moveNotes) {
          <p class="preview-note">Move notes are added to the Intervals.icu calendar; they do not move the copy. The shown location may become outdated.</p>
        }
        @if (isAddSelection) {
          <button mat-button type="button" (click)="selectAllAdds()">Select all</button>
          <button mat-button type="button" (click)="clearAdds()">Select none</button>
        }
        <ul class="preview-list">
          @for (action of data.previewActions; track $index) {
            <li class="preview-action">
              <div class="preview-action-heading">
                @if (isAddSelection && action.action === 'ADD') {
                  <mat-checkbox [checked]="selectedAddIndexes.has($index)" [attr.aria-label]="'Add ' + action.name + ' on ' + action.date" (change)="setAddSelected($index, $event.checked)">
                    <span class="preview-action-label">Add · {{action.name}}</span>
                  </mat-checkbox>
                } @else {
                  <span class="preview-action-label">{{actionLabel(action.action, action.previousDate, action.recordsCopyOnceLink)}} · {{action.name}}{{isTrackingCodeAction(action) ? ' †' : ''}}</span>
                }
              </div>
              <p class="preview-action-detail">{{action.date}} · {{syncIdentity(action)}}</p>
              @if (action.action === 'CREATE_MOVE_NOTE' || action.action === 'UPDATE_MOVE_NOTE') {
                <p class="preview-action-detail">TrainingPeaks date: {{action.date}}@if (action.previousDate) { (previously recorded {{action.previousDate}}) } · Intervals.icu copy: {{action.targetDate}}</p>
                @if (action.previousNoteDate) { <p class="preview-action-detail">Existing note: {{action.previousNoteDate}}</p> }
              } @else if (action.action === 'TRACK_COPY_ONCE_DATE' && action.previousDate) {
                <p class="preview-action-detail">Previously recorded date: {{action.previousDate}}</p>
              } @else if (action.action === 'ADOPT' && action.previousDate) {
                <p class="preview-action-detail">Existing destination is on {{action.previousDate}}; it will not be changed.</p>
              } @else if (action.previousDate) {
                <p class="preview-action-detail">Previously on {{action.previousDate}}.</p>
              }
            </li>
          }
        </ul>
      } @else {
        <p><strong>{{data.scheduling ? 'No changes planned today.' : 'No changes planned.'}}</strong></p>
      }
      @if (data.alreadySynced) {
        <p>{{data.trainerRoadSyncMode === 'ADD_MISSING' ? 'Existing matches (not checked for changes)' : isTrainingPeaksToIntervalsCopyOnce ? 'Already exists' : data.trainerRoadSyncMode === 'COPY_ONCE' ? 'Previously copied' : 'Unchanged matches'}}: {{data.alreadySynced}}</p>
        @if (isTrainingPeaksToIntervalsCopyOnce && dateChangedCount) {
          <p>Dates differ (included in Already exists): {{dateChangedCount}}</p>
        }
        @if (data.matchedWorkouts?.length) {
          <ul class="preview-list">
            @for (workout of data.matchedWorkouts; track $index) {
              <li class="preview-action">
                <span class="preview-action-label">{{workout.name}}</span>
                <p class="preview-action-detail">{{workout.date}} · {{syncIdentity(workout)}}</p>
                @if (workout.targetDate) {
                  <p class="preview-action-detail">Intervals.icu copy: {{workout.targetDate}}@if (workout.intervalsId) { (event ID {{workout.intervalsId}}) }{{workout.targetDate !== workout.date ? ' · date mismatch; no automatic move' : ''}}</p>
                }
              </li>
            }
          </ul>
        }
      }
      @if (data.skipped) {
        <h3>Skipped entries</h3>
        @if (outsideWindowWorkouts.length) {
          <p><strong>Outside window</strong></p>
          <ul class="preview-list">
            @for (workout of outsideWindowWorkouts; track $index) {
              <li class="preview-skipped">
                <div class="preview-action-heading">
                  <span class="preview-skipped-name">{{workout.name}}{{hasDateMismatch(workout) ? ' · Date mismatch' : ''}}</span>
                </div>
                <p class="preview-skipped-detail">{{skippedDateDetails(workout)}}@if (skippedIdentity(workout)) { · {{skippedIdentity(workout)}} }</p>
                <p class="preview-skipped-detail">{{describeSkippedReason(workout)}}</p>
              </li>
            }
          </ul>
        }
        @if (otherSkippedWorkouts.length) {
          <ul class="preview-list">
            @for (workout of otherSkippedWorkouts; track $index) {
              <li class="preview-skipped">
                <div class="preview-action-heading">
                  <span class="preview-skipped-name">{{workout.name}}{{hasDateMismatch(workout) ? ' · Date mismatch' : ''}}</span>
                </div>
                @if (hasDateMismatch(workout)) {
                  <p class="preview-skipped-detail">{{skippedSourceTitle(workout)}}: <strong>{{workout.date}}</strong> · {{skippedTargetTitle}} copy: <strong>{{workout.relatedDate ?? 'date unknown'}}</strong></p>
                  @if (skippedIdentity(workout)) { <p class="preview-skipped-detail">{{skippedIdentity(workout)}}</p> }
                } @else {
                  <p class="preview-skipped-detail">{{skippedDateDetails(workout)}}@if (skippedIdentity(workout)) { · {{skippedIdentity(workout)}} }</p>
                }
                <p class="preview-skipped-detail">{{describeSkippedReason(workout)}}</p>
              </li>
            }
          </ul>
        }
      }
      @if (data.unidentifiedActivityDates?.length) {
        @if (data.sourcePlatform === 'TRAINER_ROAD_CALENDAR') {
          <p><strong>Unrecognized calendar entries were found on: {{data.unidentifiedActivityDates?.join(', ')}}.</strong> Please check manually.</p>
        } @else {
          <p><strong>TrainerRoad activities without workout IDs were found on: {{data.unidentifiedActivityDates?.join(', ')}}.</strong> Please check manually.@if (data.trainerRoadSyncMode === 'MIRROR' && data.targetPlatform !== 'INTERVALS') { Marked destination workouts may be removed even if they correspond to these activities.}</p>
        }
      }
      @if (data.filteredOut) {
        <p>Workouts filtered out by type: {{data.filteredOut}}</p>
      }
      @if (hasChanges && !data.scheduling && !data.feedScheduling) {
        <p>If the list of actions or, in Mirror mode, the dates requiring manual review change before confirmation, sync stops and you can preview again. This check does not compare every workout detail.</p>
        <p>If sync fails, some earlier changes may already have succeeded.</p>
      }
      @if (data.scheduling) {
        <p>If today's preview or calendar accounts change before confirmation, preview again. Future runs check the calendars again and may copy new workouts automatically.</p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button [mat-dialog-close]="false" cdkFocusInitial>{{hasChanges || data.scheduling || data.feedScheduling ? 'Cancel' : 'Close'}}</button>
      @if (hasChanges || data.scheduling || data.feedScheduling) {
        <button mat-raised-button color="primary" [disabled]="isAddSelection && selectedAddCount === 0" [mat-dialog-close]="isAddSelection ? selectedAddResult : true">{{data.scheduling || data.feedScheduling ? 'Create recurring job' : 'Sync workouts'}}</button>
      }
    </mat-dialog-actions>
  `
})
export class SyncPreviewDialogComponent {
  readonly describeSkippedWorkout = describeSkippedWorkout;
  readonly describeSkippedReason = describeSkippedReason;
  readonly selectedAddIndexes = new Set<number>();
  constructor(@Inject(MAT_DIALOG_DATA) public data: SyncPreview) {
    this.selectAllAdds();
  }

  get isAddSelection(): boolean {
    return this.data.trainerRoadSyncMode === 'ADD_MISSING' && !this.data.scheduling &&
      this.data.previewActions.some(action => action.action === 'ADD');
  }

  get selectedAddCount(): number {
    return this.selectedAddIndexes.size;
  }

  get selectedAddResult(): {selectedAddActions: SyncPreview['previewActions']} {
    return {selectedAddActions: this.data.previewActions.filter((action, index) =>
      action.action === 'ADD' && this.selectedAddIndexes.has(index))};
  }

  selectAllAdds(): void {
    this.data.previewActions.forEach((action, index) => {
      if (action.action === 'ADD') this.selectedAddIndexes.add(index);
    });
  }

  clearAdds(): void {
    this.selectedAddIndexes.clear();
  }

  setAddSelected(index: number, selected: boolean): void {
    if (selected) this.selectedAddIndexes.add(index);
    else this.selectedAddIndexes.delete(index);
  }

  skippedIdentity(workout: SkippedSyncWorkout): string {
    return describeSkippedIdentity(workout);
  }

  hasDateMismatch(workout: SkippedSyncWorkout): boolean {
    return workout.reason === 'COPY_ONCE_DATES_DIFFER' || workout.reason === 'COPY_ONCE_SOURCE_DATE_CHANGED';
  }

  skippedSourceTitle(workout: SkippedSyncWorkout): string {
    return (workout.sourcePlatform && Platform.getTitle(workout.sourcePlatform)) || 'Source';
  }

  get skippedTargetTitle(): string {
    return (this.data.targetPlatform && Platform.getTitle(this.data.targetPlatform)) || 'Destination';
  }

  skippedDateDetails(workout: SkippedSyncWorkout): string {
    const sourceTitle = this.skippedSourceTitle(workout);
    const targetTitle = this.skippedTargetTitle;
    if (this.hasDateMismatch(workout)) {
      return `${sourceTitle}: ${workout.date} · ${targetTitle} copy: ${workout.relatedDate ?? 'date unknown'}`;
    }
    if (workout.reason === 'COPY_ONCE_TARGET_OUTSIDE_WINDOW') {
      return `${sourceTitle}: ${workout.date} · ${targetTitle} copy: ${workout.outsideDate ?? 'date unknown'}`;
    }
    if (workout.reason === 'COPY_ONCE_SOURCE_OUTSIDE_WINDOW') {
      return `${sourceTitle}: ${workout.outsideDate ?? workout.date} (outside selected range)`;
    }
    return workout.date;
  }

  isTrackingCodeAction(action: SyncPreview['previewActions'][number]): boolean {
    return this.data.trainerRoadSyncMode === 'COPY_ONCE' && !this.data.scheduling &&
      this.data.allowCopyOnceSourceWrite === true && (action.action === 'ADD' || action.action === 'ADOPT');
  }

  get trackingCodeWillBeAttempted(): boolean {
    return this.data.previewActions.some(action => this.isTrackingCodeAction(action));
  }

  get sourceTitle(): string {
    return Platform.getTitle(this.data.sourcePlatform) ?? 'source';
  }

  get copyOnceSearchDescription(): string {
    if (this.data.sourcePlatform === 'TRAINING_PEAKS' && this.data.targetPlatform === 'INTERVALS') {
      const lookback = this.data.copyOnceLookbackDays ?? 90;
      const lookahead = this.data.copyOnceLookaheadDays ?? 90;
      return `The external-ID duplicate check searches ${lookback} days before and ${lookahead} days after the selected range.`;
    }
    return 'The destination is searched 14 days before and after the selected range.';
  }

  get isTrainingPeaksToIntervalsCopyOnce(): boolean {
    return this.data.trainerRoadSyncMode === 'COPY_ONCE' &&
      this.data.sourcePlatform === 'TRAINING_PEAKS' && this.data.targetPlatform === 'INTERVALS';
  }

  get dateChangedCount(): number {
    return (this.data.matchedWorkouts ?? []).filter(workout =>
      workout.targetDate != null && workout.targetDate !== workout.date,
    ).length;
  }

  syncIdentity(workout: {sourcePlatform?: string | null, sourceId?: string | null, trainerRoadId?: string | null}): string {
    const source = workout.sourcePlatform ? Platform.getTitle(workout.sourcePlatform) : 'TrainerRoad';
    return `${source} ID ${workout.sourceId ?? workout.trainerRoadId ?? ''}`;
  }

  get hasLinksToRecord(): boolean {
    return this.data.previewActions.some(action => action.action === 'TRACK_COPY_ONCE_DATE' && action.recordsCopyOnceLink);
  }

  actionLabel(action: string, previousDate?: string | null, recordsCopyOnceLink?: boolean): string {
    if (action === 'ADD') return 'Add';
    if (action === 'UPDATE') return 'Update';
    if (action === 'REMOVE') return 'Remove';
    if (action === 'ADOPT') return 'Record existing copy';
    if (action === 'TRACK_COPY_ONCE_DATE') return recordsCopyOnceLink ? 'Record verified copy link' : previousDate ? 'Update tracked date' : 'Start date tracking';
    if (action === 'CREATE_MOVE_NOTE') return 'Add move note';
    if (action === 'UPDATE_MOVE_NOTE') return 'Update move note';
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
