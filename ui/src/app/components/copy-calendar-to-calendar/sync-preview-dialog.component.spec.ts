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

  it('shows a TrainingPeaks date warning in the preview', () => {
    expect(render({...preview, trainingPeaksWarning: 'TrainingPeaks Basic may reject these dates.'}))
      .toContain('TrainingPeaks Basic may reject these dates.');
  });

  it('explains that add-only matches are not checked and does not warn about removal', () => {
    const text = render(preview);
    expect(text).toContain('No changes planned.');
    expect(text).toContain('Existing matches (not checked for changes): 1');
    expect(text).toContain('Endurance');
    expect(text).toContain('2026-11-24 · TrainerRoad ID 123');
    expect(text).toContain('activities without workout IDs');
    expect(text).not.toContain('may be removed');
    expect(text).not.toContain('Your selected workouts are already');
  });

  it('selects all additions by default and allows choosing exactly one', () => {
    const actions = [
      {action: 'ADD', date: '2026-11-24', name: 'First', trainerRoadId: '123', intervalsId: null},
      {action: 'ADD', date: '2026-11-25', name: 'Second', trainerRoadId: '456', intervalsId: null},
    ];
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: {...preview, copied: 2, previewActions: actions}},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    expect(component.selectedAddResult.selectedAddActions).toEqual(actions);
    expect(fixture.nativeElement.textContent).toContain('2 of 2 selected to add');
    const buttons = Array.from(fixture.nativeElement.querySelectorAll('button') as NodeListOf<HTMLButtonElement>);
    buttons.find(button => button.textContent?.includes('Select none'))!.click();
    fixture.detectChanges();
    expect((fixture.nativeElement.querySelector('mat-dialog-actions button:last-child') as HTMLButtonElement).disabled).toBeTrue();
    const checkboxes = fixture.nativeElement.querySelectorAll('mat-checkbox input') as NodeListOf<HTMLInputElement>;
    checkboxes[1].click();
    fixture.detectChanges();
    expect(component.selectedAddResult.selectedAddActions).toEqual([actions[1]]);
    expect(fixture.nativeElement.textContent).toContain('1 of 2 selected to add');
    buttons.find(button => button.textContent?.includes('Select all'))!.click();
    fixture.detectChanges();
    expect(component.selectedAddCount).toBe(2);
  });

  it('warns about unidentified activities in mirror mode and identifies the affected event', () => {
    const text = render({
      ...preview,
      trainerRoadSyncMode: 'MIRROR',
      updated: 1,
      previewActions: [{action: 'UPDATE', date: '2026-11-24', name: 'Workout', trainerRoadId: '123', intervalsId: '456'}],
    });
    expect(text).toContain('Unchanged matches: 1');
    expect(text).toContain('Endurance');
    expect(text).toContain('Update · Workout');
    expect(text).toContain('2026-11-24 · TrainerRoad ID 123');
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
    expect(text).toContain('Add · New workout');
    expect(text).toContain('2026-11-26 · TrainerRoad ID 321');
    expect(text).toContain('Remove · Old workout');
    expect(text).toContain('2026-11-28 · TrainerRoad ID 654');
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

  it('explains why Mirror cannot update an unverified raw TrainingPeaks ID', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], reason: 'UNVERIFIED_TRAININGPEAKS_EXTERNAL_ID'});
    expect(text).toContain('raw external ID has no matching TrainingPeaks description marker');
    expect(text).toContain('Mirror will not update it until reviewed');
  });

  it('explains why a source referencing TrainingPeaks is not copied back', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', sourcePlatform: 'INTERVALS',
      sourceId: '123', intervalsIds: [], trainingPeaksIds: ['456'], reason: 'REFERENCED_TRAININGPEAKS_WORKOUT'});
    expect(text).toContain('TrainingPeaks workout ID: 456');
    expect(text).toContain('without a confirmed reverse link; review before copying');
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
    expect(text).toContain('1 entry was skipped — review manually.');
  });

  it('explains conflicting TrainerRoad identities', () => {
    const text = describeSkippedWorkout({date: '2026-11-28', name: 'Workout', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], reason: 'CONFLICTING_TRAINERROAD_ID'});
    expect(text).toContain('TrainingPeaks and Intervals.icu have conflicting TrainerRoad IDs');
  });

  it('lets the user confirm adoption and explains missing copies', () => {
    const text = render({
      ...preview, trainerRoadSyncMode: 'COPY_ONCE', adopted: 1, skipped: 1,
      skippedWorkouts: [{date: '2026-11-24', name: 'Missing', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsIds: [], reason: 'COPY_ONCE_MISSING'}],
      previewActions: [{action: 'ADOPT', date: '2026-11-24', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456'}],
    });
    expect(text).toContain('1 existing match to record');
    expect(text).toContain('Record existing copy · Existing');
    expect(text).toContain('2026-11-24 · TrainingPeaks ID 123');
    expect(text).toContain('recorded copy was not found or is not accessible; deletion cannot be confirmed and it will not be recreated');
    expect(text).toContain('Sync workouts');
  });

  it('allows copy once confirmation with a read-only source', () => {
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: {...preview, trainerRoadSyncMode: 'COPY_ONCE', copied: 1}},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    fixture.detectChanges();
    expect((fixture.nativeElement.querySelectorAll('button')[1] as HTMLButtonElement).disabled).toBeFalse();
  });

  it('identifies original workouts receiving tracking codes only for enabled manual copies and matches', () => {
    const data: SyncPreview = {
      ...preview, trainerRoadSyncMode: 'COPY_ONCE', copied: 1, adopted: 1,
      sourcePlatform: 'TRAINING_PEAKS', allowCopyOnceSourceWrite: true,
      previewActions: [
        {action: 'ADD', date: '2026-11-24', name: 'New', sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: null},
        {action: 'ADOPT', date: '2026-11-25', name: 'Existing', sourcePlatform: 'TRAINING_PEAKS', sourceId: '124', intervalsId: '456'},
        {action: 'TRACK_COPY_ONCE_DATE', date: '2026-11-26', name: 'Tracked', sourcePlatform: 'TRAINING_PEAKS', sourceId: '125', intervalsId: '457'},
      ],
    };
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: data},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    const items = () => Array.from(fixture.nativeElement.querySelectorAll('li') as NodeListOf<HTMLLIElement>).map(li => li.textContent);
    fixture.detectChanges();
    expect(items()[0]).toContain('Add · New †');
    expect(items()[1]).toContain('Record existing copy · Existing †');
    expect(items()[2]).not.toContain('tracking code');
    expect(fixture.nativeElement.textContent).toContain('† The app will try to add a visible tracking code to each marked original TrainingPeaks workout. This may fail.');

    data.sourcePlatform = 'INTERVALS';
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('each marked original Intervals.icu workout');
    data.allowCopyOnceSourceWrite = false;
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('tracking code');
    data.allowCopyOnceSourceWrite = true;
    data.scheduling = true;
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).not.toContain('tracking code');
  });

  it('allows scheduling after an empty preview and explains future automatic runs', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', scheduling: true,
      scheduleTimezone: 'Europe/Zurich', alreadySynced: 0, filteredOut: 0, unidentifiedActivityDates: []});
    expect(text).toContain('No changes planned today.');
    expect(text).toContain('Each run checks today in Europe/Zurich');
    expect(text).toContain('destination is searched 14 days before and after the selected range');
    expect(text).toContain('Unrecorded copies outside this search window may be copied again');
    expect(text).toContain('Future runs check the calendars again and may copy new workouts automatically.');
    expect(text).toContain('Create recurring job');
    expect(text).not.toContain('Sync workouts');
  });

  it('groups known outside-window links separately with their observed dates', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', skipped: 1,
      targetPlatform: 'INTERVALS', skippedWorkouts: [{date: '2026-11-24', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsIds: ['456'], outsideDate: '2026-12-02', reason: 'COPY_ONCE_TARGET_OUTSIDE_WINDOW'}]});
    expect(text).toContain('Outside window');
    expect(text).toContain('TrainingPeaks: 2026-11-24 · Intervals.icu copy: 2026-12-02');
    expect(text).toContain('linked destination is outside the selected source range; it will not be changed');
    expect(text).toContain('it will not be changed');
  });

  it('describes different dates without guessing which workout moved', () => {
    const text = describeSkippedWorkout({date: '2026-11-25', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], relatedDate: '2026-11-24', reason: 'COPY_ONCE_DATES_DIFFER'});
    expect(text).toContain('source and destination dates differ; neither workout will be changed');
    expect(text).toContain('linked destination date: 2026-11-24');
    expect(text).not.toContain('which one moved');
  });

  it('shows the external-ID search window and the matched Intervals.icu event date', () => {
    const text = render({
      ...preview,
      trainerRoadSyncMode: 'COPY_ONCE',
      sourcePlatform: 'TRAINING_PEAKS',
      targetPlatform: 'INTERVALS',
      copied: 1,
      copyOnceLookbackDays: 30,
      copyOnceLookaheadDays: 60,
      matchedWorkouts: [{
        date: '2026-11-24', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsId: '456', targetDate: '2026-11-22',
      }],
      previewActions: [{action: 'ADD', date: '2026-11-24', name: 'Ready',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '124', intervalsId: null}],
    });
    expect(text).toContain('external-ID duplicate check searches 30 days before and 60 days after the selected range');
    expect(text).toContain('Ready to copy: 1');
    expect(text).toContain('Already exists: 1');
    expect(text).toContain('Dates differ (included in Already exists): 1');
    expect(text).not.toContain('Date changed');
    expect(text).toContain('Intervals.icu copy: 2026-11-22 (event ID 456) · date mismatch; no automatic move');
  });

  it('retains the outside date in scheduled job results', () => {
    const text = describeSkippedWorkout({date: '2026-11-25', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], outsideDate: '2026-12-01',
      reason: 'COPY_ONCE_TARGET_OUTSIDE_WINDOW'});
    expect(text).toContain('linked destination date: 2026-12-01');
  });

  it('clearly labels both dates when a Copy once link has a date mismatch', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', targetPlatform: 'INTERVALS',
      skipped: 1, skippedWorkouts: [{date: '2026-11-25', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
        sourceId: '123', intervalsIds: ['456'], relatedDate: '2026-11-24', reason: 'COPY_ONCE_DATES_DIFFER'}]});
    expect(text).toContain('Moved · Date mismatch');
    expect(text).toContain('TrainingPeaks: 2026-11-25 · Intervals.icu copy: 2026-11-24');
    expect(text).toContain('source and destination dates differ; neither workout will be changed');
  });

  it('emphasizes both dates in a mismatch without hiding the IDs', () => {
    TestBed.configureTestingModule({
      imports: [SyncPreviewDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: {...preview, trainerRoadSyncMode: 'COPY_ONCE', targetPlatform: 'INTERVALS',
          skipped: 1, skippedWorkouts: [{date: '2026-11-25', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
            sourceId: '123', intervalsIds: ['456'], relatedDate: '2026-11-24', reason: 'COPY_ONCE_DATES_DIFFER'}]}},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(SyncPreviewDialogComponent);
    fixture.detectChanges();
    const item = fixture.nativeElement.querySelector('.preview-skipped') as HTMLElement;
    expect(Array.from(item.querySelectorAll('strong')).map(element => element.textContent))
      .toEqual(['2026-11-25', '2026-11-24']);
    expect(item.textContent).toContain('TrainingPeaks ID: 123');
    expect(item.textContent).toContain('Intervals.icu event ID: 456');
  });

  it('distinguishes a located but uncertain destination from an unverified location', () => {
    const workout = {date: '2026-11-25', name: 'Moved', sourcePlatform: 'TRAINING_PEAKS',
      sourceId: '123', intervalsIds: ['456'], reason: 'COPY_ONCE_UNCERTAIN' as const};
    expect(describeSkippedWorkout({...workout, relatedDate: '2026-11-24'}))
      .toContain('recorded destination event found on 2026-11-24, but its link is uncertain');
    expect(describeSkippedWorkout(workout)).toContain('copy record or identity is uncertain; review before retrying');
    expect(describeSkippedWorkout(workout)).not.toContain('location');
    expect(describeSkippedWorkout({...workout, destinationCheck: 'NOT_FOUND_OR_INACCESSIBLE'}))
      .toContain('recorded destination was not found or is not accessible; the copy link is also uncertain');
    expect(describeSkippedWorkout({...workout, destinationCheck: 'LOOKUP_FAILED'}))
      .toContain('could not check the recorded destination; its location is unknown');
    expect(describeSkippedWorkout({...workout, destinationCheck: 'MULTIPLE_MATCHES'}))
      .toContain('multiple events match the recorded destination ID');
    expect(describeSkippedWorkout({...workout, destinationCheck: 'NOT_FOUND_OR_INACCESSIBLE',
      possibleDestinations: [{id: '789', date: '2026-11-23'}]}))
      .toContain('other possible destination matches (not confirmed): ID 789 on 2026-11-23');
  });

  it('describes an existing match on a different date without claiming it moved', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', adopted: 1,
      previewActions: [{action: 'ADOPT', date: '2026-11-25', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456', previousDate: '2026-11-24'}]});
    expect(text).toContain('Existing destination is on 2026-11-24; it will not be changed.');
    expect(text).not.toContain('Previously on');
  });

  it('allows confirmation when a move note is the only change', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', moveNotes: 1,
      previewActions: [{action: 'CREATE_MOVE_NOTE', date: '2026-11-25', name: 'Moved',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456',
        previousDate: '2026-11-24', targetDate: '2026-11-24'}]});
    expect(text).toContain('Add move note · Moved');
    expect(text).toContain('2026-11-25 · TrainingPeaks ID 123');
    expect(text).toContain('TrainingPeaks date: 2026-11-25 (previously recorded 2026-11-24) · Intervals.icu copy: 2026-11-24');
    expect(text).toContain('they do not move the copy');
    expect(text).toContain('Sync workouts');
  });

  it('does not imply the source moved when updating a note after the copy moved', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', moveNotes: 1,
      previewActions: [{action: 'UPDATE_MOVE_NOTE', date: '2026-11-25', name: 'Moved copy',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456',
        previousDate: '2026-11-25', targetDate: '2026-11-26', previousNoteDate: '2026-11-25'}]});
    expect(text).toContain('TrainingPeaks date: 2026-11-25 (previously recorded 2026-11-25) · Intervals.icu copy: 2026-11-26');
    expect(text).not.toContain('copy remains');
    expect(text).not.toContain('source was');
  });

  it('allows confirmation when starting date tracking is the only change', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', trackedDates: 1,
      previewActions: [{action: 'TRACK_COPY_ONCE_DATE', date: '2026-11-25', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456'}]});
    expect(text).toContain('1 local history change');
    expect(text).toContain('Start date tracking · Existing');
    expect(text).toContain('2026-11-25 · TrainingPeaks ID 123');
    expect(text).toContain('Date tracking is saved only in this app\'s local history; it does not change either workout.');
    expect(text).toContain('Earlier moves cannot be detected.');
    expect(text).toContain('Sync workouts');
  });

  it('clearly identifies when date tracking records a new verified link', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', trackedDates: 1,
      previewActions: [{action: 'TRACK_COPY_ONCE_DATE', date: '2026-11-25', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456', recordsCopyOnceLink: true}]});
    expect(text).toContain('Record verified copy link · Existing');
    expect(text).toContain('Recording a verified copy link saves the existing destination and its source date');
    expect(text).not.toContain('Start date tracking · Existing');
  });

  it('distinguishes updating an already tracked date', () => {
    const text = render({...preview, trainerRoadSyncMode: 'COPY_ONCE', trackedDates: 1,
      previewActions: [{action: 'TRACK_COPY_ONCE_DATE', date: '2026-11-25', name: 'Existing',
        sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: '456', previousDate: '2026-11-24'}]});
    expect(text).toContain('Update tracked date · Existing');
    expect(text).toContain('2026-11-25 · TrainingPeaks ID 123');
    expect(text).toContain('Previously recorded date: 2026-11-24');
  });
});
