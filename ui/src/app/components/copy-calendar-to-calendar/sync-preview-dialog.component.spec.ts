import {TestBed} from '@angular/core/testing';
import {MAT_DIALOG_DATA, MatDialogRef} from '@angular/material/dialog';
import {describeSkippedWorkout, SyncPreview, SyncPreviewDialogComponent} from './sync-preview-dialog.component';

describe('SyncPreviewDialogComponent', () => {
  const preview: SyncPreview = {
    trainerRoadSyncMode: 'ADD_MISSING',
    startDate: '2026-11-24',
    endDate: '2026-11-30',
    copied: 0,
    updated: 0,
    removed: 0,
    alreadySynced: 1,
    skipped: 0,
    filteredOut: 1,
    unidentifiedActivityDates: ['2026-11-26'],
    matchedWorkouts: [{date: '2026-11-24', name: 'Endurance', trainerRoadId: '123'}],
    previewActions: [],
  };

  function render(data: SyncPreview): string {
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: data},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    fixture.detectChanges();
    return fixture.nativeElement.textContent.replace(/\s+/g, ' ');
  }

  it('explains that add-only matches are not checked and does not warn about removal', () => {
    const text = render(preview);
    expect(text).toContain('No changes planned.');
    expect(text).toContain('Existing matches (not checked for changes): 1');
    expect(text).toContain('2026-11-24 - Endurance (TrainerRoad ID 123)');
    expect(text).toContain('activities without workout IDs');
    expect(text).not.toContain('may be removed');
    expect(text).not.toContain('Your selected workouts are already');
  });

  it('warns about unidentified activities in mirror mode and identifies the affected event', () => {
    const text = render({
      ...preview,
      trainerRoadSyncMode: 'MIRROR',
      updated: 1,
      previewActions: [{action: 'UPDATE', date: '2026-11-24', name: 'Workout', trainerRoadId: '123', intervalsId: '456'}],
    });
    expect(text).toContain('Unchanged matches: 1');
    expect(text).toContain('2026-11-24 - Endurance (TrainerRoad ID 123)');
    expect(text).toContain('UPDATE: 2026-11-24 - Workout (TrainerRoad ID 123)');
    expect(text).not.toContain('Intervals ID 456');
    expect(text).toContain('Marked destination workouts may be removed');
    expect(text).toContain('does not compare every workout detail');
  });

  it('shows only TrainerRoad IDs for added and removed workouts', () => {
    const text = render({
      ...preview,
      trainerRoadSyncMode: 'MIRROR',
      copied: 1,
      removed: 1,
      previewActions: [
        {action: 'ADD', date: '2026-11-26', name: 'New workout', trainerRoadId: '321', intervalsId: null},
        {action: 'REMOVE', date: '2026-11-28', name: 'Old workout', trainerRoadId: '654', intervalsId: '987'},
      ],
    });
    expect(text).toContain('ADD: 2026-11-26 - New workout (TrainerRoad ID 321)');
    expect(text).toContain('REMOVE: 2026-11-28 - Old workout (TrainerRoad ID 654)');
    expect(text).not.toContain('987');
  });

  it('shows available event identities for skipped workouts', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', trainerRoadId: '123',
      sourceEventId: 'source', targetEventIds: ['target'], intervalsIds: ['456'],
      trainingPeaksIds: ['789'], reason: 'PROTECTED_EVENT'});
    expect(text).toContain('TrainerRoad ID: 123');
    expect(text).toContain('destination workout needs review; check its TrainerRoad ID and workout details');
    expect(text).toContain('Source TrainerRoad occurrence ID: source');
    expect(text).toContain('Destination TrainerRoad occurrence ID: target');
    expect(text).toContain('Intervals.icu event ID: 456');
    expect(text).toContain('TrainingPeaks workout ID: 789');
  });

  it('handles older skipped results with no optional event identities', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', trainerRoadId: '123',
      intervalsIds: [], reason: 'UNVERIFIED_SOURCE_DELETION'});
    expect(text).toContain('TrainerRoad ID: 123');
    expect(text).toContain('source deletion cannot be verified');
    expect(text).not.toContain('undefined');
  });

  it('asks for review when entries are skipped', () => {
    const text = render({...preview, skipped: 1});
    expect(text).toContain('1 entry was skipped. Please review manually.');
  });

  it('explains conflicting TrainerRoad identities', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], reason: 'CONFLICTING_TRAINERROAD_ID'});
    expect(text).toContain('TrainingPeaks and Intervals.icu have conflicting TrainerRoad IDs');
  });

  it('lets the user confirm adoption and explains missing copies', () => {
    const text = render({
      ...preview, trainerRoadSyncMode: 'COPY_ONCE', allowCopyOnceSourceWrite: true, adopted: 1, skipped: 1,
      skippedWorkouts: [{date: '2026-11-24', name: 'Missing', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsIds: [], reason: 'COPY_ONCE_MISSING'}],
      previewActions: [{action: 'ADOPT', date: '2026-11-24', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456'}],
    });
    expect(text).toContain('Record existing matches: 1');
    expect(text).toContain('ADOPT: 2026-11-24 - Existing');
    expect(text).toContain('previous copy was not found or is not accessible; it will not be recreated');
    expect(text).toContain('Sync workouts');
  });

  it('disables copy once confirmation without source-write permission', () => {
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: {...preview, trainerRoadSyncMode: 'COPY_ONCE', copied: 1}},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('allow Copy once to write a link marker');
    expect((fixture.nativeElement.querySelectorAll('button')[1] as HTMLButtonElement).disabled).toBeTrue();
  });

  it('groups known outside-window links separately with their observed dates', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', skipped: 1,
      skippedWorkouts: [{date: '2026-11-24', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsIds: ['456'], outsideDate: '2026-12-02', reason: 'COPY_ONCE_TARGET_OUTSIDE_WINDOW'}]});
    expect(text).toContain('Outside window');
    expect(text).toContain('linked destination is outside the window on 2026-12-02');
    expect(text).toContain('it will not be changed');
  });

  it('allows confirmation when a move note is the only change', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', moveNotes: 1,
      previewActions: [{action: 'CREATE_MOVE_NOTE', date: '2026-11-25', name: 'Moved',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456',
        previousDate: '2026-11-24', targetDate: '2026-11-24'}]});
    expect(text).toContain('ADD INTERVALS.ICU NOTE: 2026-11-25 - Moved');
    expect(text).toContain('source was 2026-11-24; copy remains 2026-11-24');
    expect(text).toContain('Sync workouts');
  });

  it('allows confirmation when starting date tracking is the only change', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', trackedDates: 1,
      previewActions: [{action: 'TRACK_COPY_ONCE_DATE', date: '2026-11-25', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456'}]});
    expect(text).toContain('START TRACKING SOURCE DATE: 2026-11-25 - Existing');
    expect(text).toContain('Sync workouts');
  });
});
