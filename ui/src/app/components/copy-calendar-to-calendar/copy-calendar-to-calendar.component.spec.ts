import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {MatDialog} from '@angular/material/dialog';
import {MatTooltip} from '@angular/material/tooltip';
import {By} from '@angular/platform-browser';
import {of, throwError} from 'rxjs';
import {ConfigurationClient} from 'infrastructure/client/configuration.client';
import {WorkoutClient} from 'infrastructure/client/workout.client';
import {NotificationService} from 'infrastructure/notification.service';
import {Platform} from 'infrastructure/platform';
import {CopyCalendarToCalendarComponent, ScheduleConflictDialogComponent} from './copy-calendar-to-calendar.component';

describe('Mirror confirmation', () => {
  it('warns for Basic dates after today in the TrainingPeaks timezone', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP}];
    fixture.detectChanges();
    const now = new Date('2026-03-29T22:30:00Z');
    component.platformsInfo = {TRAINING_PEAKS: {isPremium: false, timeZone: 'Europe/Zurich'}};
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-03-30', now)).toBeNull();
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-03-31', now))
      .toContain('after 2026-03-30');
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-04-01', now))
      .toContain('after 2026-03-30');
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-03-30', new Date('2026-03-29T21:30:00Z')))
      .toContain('after 2026-03-29');
    expect(component.trainingPeaksWarning(Platform.DIRECTION_TP_INT, '2026-04-01', now)).toBeNull();
    component.platformsInfo.TRAINING_PEAKS.isPremium = true;
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-04-01', now)).toBeNull();
    component.platformsInfo.TRAINING_PEAKS = {isPremium: false, timeZone: 'bad-zone'};
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-04-01', now)).toContain('timezone is invalid');
    component.platformsInfo.TRAINING_PEAKS = {isPremium: false};
    expect(component.trainingPeaksWarning(Platform.DIRECTION_INT_TP, '2026-04-01', now)).toContain('tier or timezone is unavailable');
    fixture.destroy();
  });

  it('passes the Basic date warning to the confirmation preview', () => {
    const dialog = {open: jasmine.createSpy().and.returnValue({afterClosed: () => of(false)})};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {
          getAllPlatformInfo: () => of({TRAINING_PEAKS: {isPremium: false, timeZone: 'Europe/Zurich'}}),
          getConfig: () => of({config: {}}),
        }},
        {provide: WorkoutClient, useValue: {
          getScheduleRequests: () => of([]),
          previewCalendarToCalendar: () => of({previewActions: [], unidentifiedActivityDates: []}),
        }},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TrainerRoad to TrainingPeaks', value: Platform.DIRECTION_TR_TP}];
    fixture.detectChanges();
    component.formGroup.patchValue({horizon: 'custom', startDate: new Date(2099, 0, 1), endDate: new Date(2099, 0, 2)});
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('TrainingPeaks Basic may reject workouts');
    component.submit();
    expect(dialog.open.calls.mostRecent().args[1].data.trainingPeaksWarning)
      .toContain('TrainingPeaks Basic may reject workouts');
    fixture.destroy();
  });

  it('offers only today and mirror for the TrainerRoad calendar feed', () => {
    const workoutClient = {
      getScheduleRequests: () => of([]),
      calendarFeedToday: () => of('2026-12-27'),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of({previewActions: [], unidentifiedActivityDates: []})),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(false)})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    const direction = {sourcePlatform: Platform.TRAINER_ROAD_CALENDAR.key, targetPlatform: Platform.TRAINING_PEAKS.key};
    component.directions = [{title: 'Calendar to TrainingPeaks', value: direction}];
    fixture.detectChanges();
    expect(component.formGroup.value.trainerRoadSyncMode).toBe('MIRROR');
    expect(fixture.nativeElement.textContent).toContain('Preview today');
    expect(fixture.nativeElement.textContent).not.toContain('Preview tomorrow');
    expect(fixture.nativeElement.textContent).not.toContain('Add missing workouts (default)');
    expect(fixture.nativeElement.querySelector('[formControlName="defaultStartTime"]')).not.toBeNull();
    component.formGroup.patchValue({allowStaleRemoval: true, defaultStartTime: '19:00'});
    component.today();
    const args = workoutClient.previewCalendarToCalendar.calls.mostRecent().args;
    expect(args[0]).toBe('2026-12-27');
    expect(args[1]).toBe('2026-12-27');
    expect(args[4]).toBe('19:00');
    expect(args[5]).toBe('MIRROR');
    expect(args[7]).toEqual(direction);
    fixture.destroy();
  });

  it('previews the calendar feed before creating a recurring job', () => {
    let confirmed = false;
    const workoutClient = {
      getScheduleRequests: () => of([]),
      calendarFeedToday: () => of('2026-12-27'),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of({previewActions: [], unidentifiedActivityDates: []})),
      scheduleCopyCalendarToCalendar: jasmine.createSpy().and.returnValue(of({})),
    };
    const dialog = {open: jasmine.createSpy().and.callFake(() => ({afterClosed: () => of(confirmed)}))};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'Calendar to TrainingPeaks', value: {
      sourcePlatform: Platform.TRAINER_ROAD_CALENDAR.key, targetPlatform: Platform.TRAINING_PEAKS.key,
    }}];
    fixture.detectChanges();
    component.formGroup.patchValue({allowStaleRemoval: true});
    component.scheduleToday();
    expect(workoutClient.previewCalendarToCalendar).toHaveBeenCalled();
    expect(workoutClient.scheduleCopyCalendarToCalendar).not.toHaveBeenCalled();
    confirmed = true;
    component.scheduleToday();
    expect(workoutClient.scheduleCopyCalendarToCalendar).toHaveBeenCalledTimes(1);
    expect(workoutClient.previewCalendarToCalendar.calls.mostRecent().args[0]).toBe('2026-12-27');
    expect(dialog.open.calls.mostRecent().args[1].data.feedScheduling).toBeTrue();
    fixture.destroy();
  });

  it('places workout types before the one-time range controls in each sync mode', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
      {title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP},
      {title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT},
    ];
    fixture.detectChanges();
    for (const direction of [Platform.DIRECTION_TP_INT, Platform.DIRECTION_INT_TP, Platform.DIRECTION_TR_INT]) {
      component.formGroup.patchValue({direction});
      component.directionChanged();
      for (const mode of direction === Platform.DIRECTION_TR_INT ? ['ADD_MISSING', 'MIRROR'] : ['ADD_MISSING', 'COPY_ONCE', 'MIRROR']) {
        component.formGroup.patchValue({trainerRoadSyncMode: mode, horizon: 'custom'});
        component.syncModeChanged();
        fixture.detectChanges();
        const types: HTMLElement = fixture.nativeElement.querySelector('[formControlName="trainingTypes"]');
        const horizon: HTMLElement = fixture.nativeElement.querySelector('[formControlName="horizon"]');
        const date: HTMLElement = fixture.nativeElement.querySelector('[formControlName="startDate"]');
        expect(types.compareDocumentPosition(horizon) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
        expect(types.compareDocumentPosition(date) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
      }
    }
    fixture.destroy();
  });

  it('offers copy once only for TrainingPeaks and Intervals and explains recurring jobs', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TP to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Known missing copies are kept for review rather than recreated');
    const initialStart = component.formGroup.value.startDate;
    const initialEnd = component.formGroup.value.endDate;
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    fixture.detectChanges();
    expect(component.formGroup.value.horizon).toBe('2');
    expect(component.formGroup.value.startDate).toEqual(initialStart);
    expect(component.formGroup.value.endDate).toEqual(initialEnd);
    expect(fixture.nativeElement.textContent).toContain('One-time sync range');
    expect(fixture.nativeElement.textContent).toContain('Preview today');
    expect(fixture.nativeElement.textContent).toContain('Preview today before creating the job');
    expect(fixture.nativeElement.textContent).toContain('Tracking codes and move notes are manual only');
    expect(fixture.nativeElement.textContent).toContain('The duplicate check searches the selected range');
    expect(fixture.nativeElement.textContent).toContain('Known missing or inaccessible copies are skipped for review');
    expect(fixture.nativeElement.textContent).toContain('Recognizable copies may be matched, offered for verified linking, or skipped for review');
    expect(fixture.nativeElement.textContent).toContain('Known missing copies and uncertain writes are skipped for review; unrecorded copies may be created again');
    expect(fixture.nativeElement.textContent).toContain('Calendar syncs in this app run one at a time');
    expect(fixture.nativeElement.textContent).toContain('A preview can become outdated while waiting');
    expect(fixture.nativeElement.textContent).toContain('Other app instances and integrations are not coordinated');
    expect(fixture.nativeElement.textContent).toContain('90 days each by default, configurable from 1 to 365');
    expect(fixture.nativeElement.textContent).toContain('Workouts outside this window may be copied again');
    expect(component.formGroup.value.copyOnceMoveNotes).toBeFalse();
    expect(component.formGroup.value.allowCopyOnceSourceWrite).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Add a tracking code to original TrainingPeaks workouts');
    expect(fixture.nativeElement.textContent).toContain('does not prove a copy still exists');
    expect(fixture.nativeElement.textContent).toContain("Leave unchecked to keep original workouts unchanged");
    expect(fixture.nativeElement.textContent).toContain('Back up your app data either way');
    expect(fixture.nativeElement.textContent).toContain('Add a note when a TrainingPeaks workout moves');
    expect(fixture.nativeElement.textContent).toContain('notes appear in Intervals.icu on the new TrainingPeaks date');
    expect(fixture.nativeElement.textContent).toContain('older notes may lack a check time');
    const advanced = Array.from(fixture.nativeElement.querySelectorAll('details') as NodeListOf<HTMLDetailsElement>)
      .find(details => details.querySelector('summary')?.textContent?.trim() === 'Advanced options')!;
    expect(advanced.open).toBeFalse();
    expect(advanced.querySelector('[formControlName="copyOnceMoveNotes"]')).not.toBeNull();
    advanced.querySelector('summary')!.click();
    fixture.detectChanges();
    expect(advanced.open).toBeTrue();
    component.formGroup.patchValue({copyOnceMoveNotes: true, allowCopyOnceSourceWrite: true});
    component.formGroup.patchValue({direction: Platform.DIRECTION_INT_TP});
    component.directionChanged();
    fixture.detectChanges();
    expect(component.formGroup.value.copyOnceMoveNotes).toBeFalse();
    expect(component.formGroup.value.allowCopyOnceSourceWrite).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Add a tracking code to original Intervals.icu workouts');
    expect(fixture.nativeElement.textContent).toContain("This can help identify copies if the app's history is lost");
    expect(fixture.nativeElement.textContent).not.toContain('Add a note when a TrainingPeaks workout moves');
    expect(fixture.nativeElement.textContent).not.toContain('Advanced options');
    component.formGroup.patchValue({allowCopyOnceSourceWrite: true, trainerRoadSyncMode: 'ADD_MISSING'});
    component.syncModeChanged();
    expect(component.formGroup.value.allowCopyOnceSourceWrite).toBeFalse();
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    component.formGroup.patchValue({direction: Platform.DIRECTION_TR_INT});
    component.directionChanged();
    fixture.detectChanges();
    expect(component.formGroup.value.trainerRoadSyncMode).toBe('ADD_MISSING');
    expect(fixture.nativeElement.textContent).not.toContain('Copy once');
    fixture.destroy();
  });

  it('requires valid duplicate-check settings to be saved before Copy Once', () => {
    const configurationClient = {
      getAllPlatformInfo: () => of({}),
      getConfig: () => of({config: {}}),
      updateConfig: jasmine.createSpy().and.returnValue(of({})),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: configurationClient},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TP to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    fixture.detectChanges();

    expect(component.copyOnceSettingsForm.value).toEqual({
      copyOnceLookbackDays: 90,
      copyOnceLookaheadDays: 90,
    });
    const settingsInputs = fixture.nativeElement.querySelectorAll('.copy-once-settings-fields input');
    expect(settingsInputs.length).toBe(2);
    expect(settingsInputs[0].getAttribute('aria-describedby')).toBe('copy-once-settings-help');
    expect(settingsInputs[1].getAttribute('aria-describedby')).toBe('copy-once-settings-help');
    expect(fixture.nativeElement.querySelector('#copy-once-settings-help').textContent)
      .toContain('How far before/after the selected sync range to search Intervals.icu');
    expect(component.isCopyOnceOperationBlocked()).toBeTrue();

    component.copyOnceSettingsForm.patchValue({
      copyOnceLookbackDays: 0,
      copyOnceLookaheadDays: 366,
    });
    component.saveCopyOnceSettings();
    expect(configurationClient.updateConfig).not.toHaveBeenCalled();

    component.copyOnceSettingsForm.patchValue({
      copyOnceLookbackDays: 30,
      copyOnceLookaheadDays: 60,
    });
    component.saveCopyOnceSettings();
    expect(configurationClient.updateConfig).toHaveBeenCalled();
    expect(component.hasUnsavedCopyOnceSettings()).toBeFalse();
    expect(component.isCopyOnceOperationBlocked()).toBeFalse();
    fixture.destroy();
  });

  it('preserves the selected manual range in copy once previews in both directions', () => {
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of({})),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(false)})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
      {title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP},
    ];
    fixture.detectChanges();
    component.formGroup.patchValue({horizon: 'custom', startDate: new Date(2030, 0, 10), endDate: new Date(2030, 0, 25)});
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    for (const direction of [Platform.DIRECTION_TP_INT, Platform.DIRECTION_INT_TP]) {
      component.formGroup.patchValue({direction});
      component.directionChanged();
      fixture.detectChanges();
      component.submit();
      expect(workoutClient.previewCalendarToCalendar.calls.mostRecent().args.slice(0, 2))
        .toEqual(['2030-01-10', '2030-01-25']);
    }
    fixture.destroy();
  });

  it('requires a recurring preview and confirmation for copy once in both directions', () => {
    let confirmed = false;
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewScheduledCopyOnce: jasmine.createSpy().and.returnValue(of({
        preview: {startDate: '2026-12-12', endDate: '2026-12-12', previewActions: []},
        timezone: 'Europe/Zurich', token: 'preview-token',
      })),
      scheduleCopyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(null)),
    };
    const dialog = {open: jasmine.createSpy().and.callFake(() => ({afterClosed: () => of(confirmed)}))};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
      {title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP},
    ];
    fixture.detectChanges();
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE', skipSynced: false,
      copyOnceMoveNotes: true, allowCopyOnceSourceWrite: true});

    component.scheduleToday();
    expect(workoutClient.scheduleCopyCalendarToCalendar).not.toHaveBeenCalled();
    expect(dialog.open.calls.mostRecent().args[1].data.scheduling).toBeTrue();
    expect(dialog.open.calls.mostRecent().args[1].data.scheduleTimezone).toBe('Europe/Zurich');

    confirmed = true;
    for (const direction of [Platform.DIRECTION_TP_INT, Platform.DIRECTION_INT_TP]) {
      component.formGroup.patchValue({direction});
      component.scheduleToday();
      expect(workoutClient.previewScheduledCopyOnce.calls.mostRecent().args)
        .toEqual([component.formGroup.value.trainingTypes, true, null, direction, 60]);
      const args = workoutClient.scheduleCopyCalendarToCalendar.calls.mostRecent().args;
      expect(args[3]).toBeTrue();
      expect(args[7]).toEqual(direction);
      expect(args[9]).toBe('preview-token');
    }
    expect(workoutClient.scheduleCopyCalendarToCalendar).toHaveBeenCalledTimes(2);
    fixture.destroy();
  });

  it('shows conflicting scheduled paths and a choice to cancel or continue', () => {
    TestBed.configureTestingModule({imports: [ScheduleConflictDialogComponent, NoopAnimationsModule]});
    const ref = TestBed.inject(MatDialog).open(ScheduleConflictDialogComponent, {
      data: {
        direction: Platform.DIRECTION_TP_INT,
        conflicts: [{id: 1, message: 'TrainerRoad → Intervals.icu is already scheduled with TrainerRoad as its source.'}],
      },
    });
    ref.componentRef!.changeDetectorRef.detectChanges();
    const text = document.querySelector('mat-dialog-container')!.textContent!;
    expect(text).toContain('Not recommended');
    expect(text).toContain('TrainingPeaks → Intervals.icu');
    expect(text).toContain('TrainerRoad → Intervals.icu');
    expect(text).toContain('Cancel');
    expect(text).toContain('Schedule anyway');
    ref.close();
  });

  it('enables Intervals and TrainingPeaks mirror in both directions with future ranges', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
      {title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP},
    ];
    fixture.detectChanges();

    const guidance = fixture.nativeElement.querySelector('.sync-path-table') as HTMLTableElement;
    expect(guidance.rows.length).toBe(6);
    expect(guidance.textContent).toContain('Supported chain');
    expect(guidance.textContent).toContain('ID conflicts can prevent a sync');
    expect(guidance.textContent).not.toContain('Intervals.icu workout steps are not transferred');
    expect(fixture.nativeElement.textContent).toContain('does not guarantee that TrainerRoad runs first');
    expect(fixture.componentInstance.isReconciliationSupported(Platform.DIRECTION_TP_INT)).toBeTrue();
    expect(fixture.componentInstance.isReconciliationSupported(Platform.DIRECTION_INT_TP)).toBeTrue();
    expect(fixture.componentInstance.scheduleIntervalPreset.value).toBe('60');
    expect(fixture.nativeElement.textContent).toContain('Choose a date range to sync');
    expect(fixture.nativeElement.textContent).toContain('Choose how to sync workouts in the selected direction.');
    expect(fixture.nativeElement.textContent).not.toContain('TrainingPeaks Basic (free) accounts');
    expect(fixture.nativeElement.querySelector('#structured-sync-warning').textContent).toContain('Supported workout steps can transfer in the selected direction');
    expect(fixture.nativeElement.textContent).toContain('TrainingPeaks and Intervals.icu can sync in either direction.');
    expect(fixture.nativeElement.textContent).toContain('Each sync runs only in the selected direction.');
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_INT_TP});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('#structured-sync-warning').textContent).toContain('device compatibility and execution are not guaranteed');
    expect(fixture.nativeElement.textContent).toContain('TrainingPeaks account tier or timezone is unavailable');
    expect(fixture.nativeElement.textContent).toContain('Choose a date range to sync');
    expect(fixture.nativeElement.textContent).toContain('Choose how to sync workouts in the selected direction.');
    expect(fixture.componentInstance.scheduleIntervalPreset.value).toBe('60');
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TR_INT});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Choose how to sync workouts in the selected direction.');
    expect(fixture.nativeElement.textContent).toContain('Sync is one way, from TrainerRoad to TrainingPeaks or Intervals.icu.');
    expect(fixture.nativeElement.textContent).not.toContain('TrainingPeaks and Intervals.icu can sync in either direction.');
    expect(fixture.componentInstance.scheduleIntervalPreset.value).toBe('3');
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TR_TP});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Choose how to sync workouts in the selected direction.');
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TP_INT});
    fixture.componentInstance.formGroup.patchValue({horizon: '7'});
    fixture.componentInstance.applyHorizon();
    expect(fixture.componentInstance.formGroup.value.horizon).toBe('7');
    const expectedEnd = new Date(fixture.componentInstance.formGroup.value.startDate);
    expectedEnd.setDate(expectedEnd.getDate() + 6);
    expect(fixture.componentInstance.formGroup.value.endDate.toDateString()).toBe(expectedEnd.toDateString());
    fixture.destroy();
  });

  it('previews custom past and future ranges in supported directions', () => {
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of({})),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(false)})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
      {title: 'Intervals to TrainingPeaks', value: Platform.DIRECTION_INT_TP},
      {title: 'TrainerRoad to TrainingPeaks', value: Platform.DIRECTION_TR_TP},
      {title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT},
    ];
    fixture.detectChanges();

    for (const direction of [Platform.DIRECTION_TP_INT, Platform.DIRECTION_INT_TP, Platform.DIRECTION_TR_TP, Platform.DIRECTION_TR_INT]) {
      for (const [year, expectedStart, expectedEnd] of [
        [2020, '2020-01-10', '2020-01-25'],
        [2030, '2030-01-10', '2030-01-25'],
      ] as const) {
        component.formGroup.patchValue({
          direction, horizon: 'custom', startDate: new Date(year, 0, 10), endDate: new Date(year, 0, 25),
        });
        fixture.detectChanges();
        expect(component.formGroup.valid).toBeTrue();
        component.submit();
        expect(workoutClient.previewCalendarToCalendar.calls.mostRecent().args.slice(0, 2))
          .toEqual([expectedStart, expectedEnd]);
      }
    }
    fixture.destroy();
  });

  it('uses the current local day for today and tomorrow after midnight', () => {
    jasmine.clock().install();
    try {
      jasmine.clock().mockDate(new Date(2026, 10, 24, 23, 55));
      const workoutClient = {
        getScheduleRequests: () => of([]),
        previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of({})),
      };
      TestBed.configureTestingModule({
        imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
        providers: [
          {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
          {provide: WorkoutClient, useValue: workoutClient},
          {provide: NotificationService, useValue: {}},
          {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(false)})}},
        ],
      });
      const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
      fixture.componentInstance.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
      fixture.detectChanges();
      jasmine.clock().mockDate(new Date(2026, 10, 25, 0, 5));

      fixture.componentInstance.today();
      fixture.componentInstance.tomorrow();

      expect(workoutClient.previewCalendarToCalendar.calls.argsFor(0).slice(0, 2)).toEqual(['2026-11-25', '2026-11-25']);
      expect(workoutClient.previewCalendarToCalendar.calls.argsFor(1).slice(0, 2)).toEqual(['2026-11-26', '2026-11-26']);
      fixture.destroy();
    } finally {
      jasmine.clock().uninstall();
    }
  });

  it('reports a created job even when refreshing the job list fails', () => {
    const notification = {success: jasmine.createSpy('success'), error: jasmine.createSpy('error')};
    const workoutClient = {
      getScheduleRequests: jasmine.createSpy().and.returnValues(of([]), of([]), throwError(() => new Error('unavailable'))),
      scheduleCopyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(null)),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: notification},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.detectChanges();

    fixture.componentInstance.scheduleToday();

    expect(workoutClient.scheduleCopyCalendarToCalendar.calls.mostRecent().args[8]).toBe(3);
    expect(notification.success).toHaveBeenCalledOnceWith('Scheduled sync job');
    expect(notification.error).toHaveBeenCalledOnceWith(jasmine.stringMatching(/was scheduled.*will run until deleted/));
    expect(fixture.componentInstance.inProgress).toBeFalse();
    fixture.destroy();
  });

  it('warns for conflicting schedule paths in either order and enforces workout-type overlap', () => {
    let existing: any[] = [];
    let confirm = false;
    let onConfirm = () => {};
    const workoutClient = {
      getScheduleRequests: () => of(existing),
      scheduleCopyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(null)),
    };
    const notification = {success: jasmine.createSpy(), warning: jasmine.createSpy(), error: jasmine.createSpy()};
    const dialog = {open: jasmine.createSpy().and.callFake(() => ({afterClosed: () => {
      if (confirm) onConfirm();
      return of(confirm);
    }}))};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: notification},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.detectChanges();

    const pairs = [
      [Platform.DIRECTION_TR_TP, Platform.DIRECTION_TR_INT, false],
      [Platform.DIRECTION_TR_TP, Platform.DIRECTION_TP_INT, false],
      [Platform.DIRECTION_TR_INT, Platform.DIRECTION_INT_TP, false],
      [Platform.DIRECTION_TR_TP, Platform.DIRECTION_INT_TP, true],
      [Platform.DIRECTION_TR_INT, Platform.DIRECTION_TP_INT, true],
      [Platform.DIRECTION_TP_INT, Platform.DIRECTION_INT_TP, true],
    ] as const;
    for (const [first, second, warning] of pairs) {
      for (const [scheduled, proposed] of [[first, second], [second, first]]) {
        existing = [{id: 1, requestJson: JSON.stringify({...scheduled, types: ['RUN']})}];
        component.formGroup.patchValue({direction: proposed});
        dialog.open.calls.reset();
        workoutClient.scheduleCopyCalendarToCalendar.calls.reset();
        component.scheduleToday();
        expect(dialog.open).toHaveBeenCalledTimes(warning ? 1 : 0);
        expect(workoutClient.scheduleCopyCalendarToCalendar).toHaveBeenCalledTimes(warning ? 0 : 1);
        if (warning) {
          expect(dialog.open.calls.mostRecent().args[1].data.conflicts[0].message).toContain('already scheduled');
        }
      }
    }

    existing = [{id: 1, requestJson: JSON.stringify({...Platform.DIRECTION_TR_INT, types: ['BIKE']})}];
    component.formGroup.patchValue({direction: Platform.DIRECTION_TR_INT});
    workoutClient.scheduleCopyCalendarToCalendar.calls.reset();
    component.scheduleToday();
    expect(notification.warning).toHaveBeenCalledWith(jasmine.stringMatching(/Already scheduled: Ride/));
    expect(workoutClient.scheduleCopyCalendarToCalendar).not.toHaveBeenCalled();

    existing = [{id: 1, requestJson: JSON.stringify({...Platform.DIRECTION_TR_INT, types: ['RUN']})}];
    component.formGroup.patchValue({direction: Platform.DIRECTION_TP_INT});
    confirm = true;
    component.scheduleToday();
    expect(workoutClient.scheduleCopyCalendarToCalendar).toHaveBeenCalledTimes(1);

    workoutClient.scheduleCopyCalendarToCalendar.calls.reset();
    onConfirm = () => existing.push({id: 2, requestJson: JSON.stringify({...Platform.DIRECTION_INT_TP, types: ['RUN']})});
    component.scheduleToday();
    expect(notification.error).toHaveBeenCalledWith(jasmine.stringMatching(/jobs changed.*try again/i));
    expect(workoutClient.scheduleCopyCalendarToCalendar).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('uses hours and minutes for custom schedules without blocking manual sync', () => {
    const workoutClient = {
      getScheduleRequests: () => of([]),
      scheduleCopyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(null)),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}, error: () => {}}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.detectChanges();

    component.scheduleIntervalPreset.setValue('60');
    component.scheduleToday();
    expect(workoutClient.scheduleCopyCalendarToCalendar.calls.mostRecent().args[8]).toBe(60);
    component.scheduleIntervalPreset.setValue('custom');
    for (const [hours, minutes] of [[0, 2], [24, 1], [-1, 3], [0, -1], [1.5, 0], [0, 3.5], [25, 0], [1, 60], [null, 3], [0, null]]) {
      component.customIntervalHours.setValue(hours);
      component.customIntervalMinutes.setValue(minutes);
      fixture.detectChanges();
      expect(component.isScheduleIntervalInvalid()).toBeTrue();
      expect(fixture.nativeElement.querySelector('#btn-confirm').disabled).toBeFalse();
      component.scheduleToday();
    }
    expect(workoutClient.scheduleCopyCalendarToCalendar).toHaveBeenCalledTimes(1);
    for (const [hours, minutes, expected] of [[0, 3, 3], [1, 1, 61], [24, 0, 1440]]) {
      component.customIntervalHours.setValue(hours);
      component.customIntervalMinutes.setValue(minutes);
      expect(component.isScheduleIntervalInvalid()).toBeFalse();
      component.scheduleToday();
      expect(workoutClient.scheduleCopyCalendarToCalendar.calls.mostRecent().args[8]).toBe(expected);
    }
    fixture.destroy();
  });

  it('requires confirmation inside the selected option and clears it when leaving Mirror', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [
      {title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT},
      {title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT},
    ];
    fixture.componentInstance.trainingTypes = [{title: 'Ride', value: 'BIKE'}];
    fixture.detectChanges();

    const root: HTMLElement = fixture.nativeElement;
    const timeHelp = fixture.debugElement.query(By.css('button[aria-label="About the default start time"]'));
    expect(timeHelp.injector.get(MatTooltip).message).toContain('TrainerRoad\'s time takes priority');
    const selectMode = (mode: string) => {
      root.querySelector<HTMLInputElement>(`mat-radio-button input[value="${mode}"]`)!.click();
      fixture.detectChanges();
    };
    const preview = () => root.querySelector<HTMLButtonElement>('#btn-confirm')!;
    const confirm = () => root.querySelector<HTMLInputElement>('mat-checkbox input')!;

    expect(root.querySelector('mat-checkbox')).toBeNull();
    selectMode('MIRROR');
    const mirrorCard = root.querySelectorAll('.sync-mode-option')[1];
    expect(mirrorCard.querySelector('mat-checkbox')).not.toBeNull();
    expect(mirrorCard.querySelector('mat-radio-button mat-checkbox')).toBeNull();
    expect(root.querySelector('#mirror-risk-details')!.textContent)
      .toContain('including manual edits and workouts not created by this app');
    expect(confirm().checked).toBeFalse();
    expect(preview().disabled).toBeTrue();

    confirm().click();
    fixture.detectChanges();
    expect(preview().disabled).toBeFalse();
    selectMode('ADD_MISSING');
    selectMode('MIRROR');
    expect(confirm().checked).toBeFalse();
    expect(preview().disabled).toBeTrue();

    confirm().click();
    fixture.detectChanges();
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TP_INT});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();
    const trainingPeaksTimeHelp = fixture.debugElement.query(By.css('button[aria-label="About the default start time"]'));
    expect(trainingPeaksTimeHelp.injector.get(MatTooltip).message).toContain("TrainingPeaks' time takes priority");
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TR_INT});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();
    expect(confirm().checked).toBeFalse();
    expect(preview().disabled).toBeTrue();
    fixture.destroy();
  });

  it('shows each scheduled job default time or that none is configured', () => {
    const request = {
      ...Platform.DIRECTION_TR_INT,
      types: ['BIKE'],
      trainerRoadSyncMode: 'MIRROR',
      allowStaleRemoval: true,
      mirrorByTrainerRoadId: true,
      allowUnidentifiedSourceRemoval: true,
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([
          {id: 1, requestJson: JSON.stringify({...request, defaultStartTime: '12:01'})},
          {id: 2, requestJson: JSON.stringify({...request, defaultStartTime: '00:00', intervalMinutes: 60})},
          {id: 3, requestJson: JSON.stringify({...request, defaultStartTime: null, intervalMinutes: 61})},
          {id: 4, requestJson: JSON.stringify({...request, defaultStartTime: '', intervalMinutes: 1440})},
          {id: 5, requestJson: JSON.stringify(request)},
        ])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.componentInstance.trainingTypes = [{title: 'Ride', value: 'BIKE'}];
    fixture.detectChanges();

    const recurring: HTMLElement = fixture.nativeElement.querySelector('#recurring-sync');
    const jobList: HTMLElement = fixture.nativeElement.querySelector('#all-scheduled-jobs');
    expect(recurring.compareDocumentPosition(jobList) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(recurring.textContent).toContain('Create recurring job');
    expect(recurring.textContent).toContain('Jobs continue until deleted');
    expect(jobList.textContent).toContain('Deleting a job prevents future runs; a run already in progress may still finish.');
    const jobs: NodeListOf<HTMLElement> = fixture.nativeElement.querySelectorAll('.scheduled-job');
    expect(jobs.length).toBe(5);
    expect(jobs[0].querySelector('button')?.getAttribute('aria-describedby')).toBe('delete-job-hint');
    expect(jobs[0].textContent).toContain('Default time: 12:01');
    expect(jobs[0].textContent).toContain('Frequency: Every 3 minutes');
    expect(jobs[1].textContent).toContain('Frequency: Every 1 hour');
    expect(jobs[2].textContent).toContain('Frequency: Every 1 hour 1 minute');
    expect(jobs[3].textContent).toContain('Frequency: Every 24 hours');
    expect(jobs[1].textContent).toContain('Default time: 00:00');
    for (const job of Array.from(jobs).slice(2)) {
      expect(job.textContent).toContain('No default time configured');
    }
    fixture.destroy();
  });

  it('explains how to recover a scheduled copy once account change', () => {
    const request = {...Platform.DIRECTION_TP_INT, types: ['BIKE'], trainerRoadSyncMode: 'COPY_ONCE'};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([{
          id: 1, requestJson: JSON.stringify(request),
          lastResultJson: JSON.stringify({failed: true, failureReason: 'COPY_ONCE_ACCOUNT_CHANGED'}),
        }])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('A calendar account changed. Delete and recreate this job after a new preview.');
    expect(fixture.nativeElement.textContent).toContain("Calendar day: Configured timezone, or Intervals.icu athlete's timezone when unset");
    fixture.destroy();
  });

  it('marks old copy once jobs as paused before their next run', () => {
    const request = {...Platform.DIRECTION_TP_INT, types: ['BIKE'], trainerRoadSyncMode: 'COPY_ONCE'};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([
          {id: 1, requestJson: JSON.stringify(request)},
          {id: 2, requestJson: JSON.stringify({...request, copyOncePolicyVersion: 1})},
        ])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    const jobs: NodeListOf<HTMLElement> = fixture.nativeElement.querySelectorAll('.scheduled-job');
    expect(jobs[0].textContent).toContain('Paused: Copy once behavior changed');
    expect(jobs[1].textContent).not.toContain('Paused: Copy once behavior changed');
    fixture.destroy();
  });

  it('explains scheduled copy once failures without exposing provider messages', () => {
    const request = {...Platform.DIRECTION_TP_INT, types: ['BIKE'], trainerRoadSyncMode: 'COPY_ONCE'};
    const reasons = ['COPY_ONCE_SOURCE_CHANGED', 'COPY_ONCE_PENDING', 'COPY_ONCE_FAILED'];
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of(reasons.map((failureReason, id) => ({
          id, requestJson: JSON.stringify(request), lastResultJson: JSON.stringify({
            failed: true, failureReason, failurePlatform: 'INTERVALS', providerHttpStatus: 403,
          }),
        }))) }},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    const jobs: NodeListOf<HTMLElement> = fixture.nativeElement.querySelectorAll('.scheduled-job');
    expect(jobs[0].textContent).toContain('A source workout moved or became inaccessible');
    expect(jobs[1].textContent).toContain('A copy could not be confirmed and is pending');
    expect(jobs[1].textContent).toContain('HTTP 403');
    expect(jobs[1].textContent).toContain('Intervals.icu');
    expect(jobs[2].textContent).toContain('Check provider access');
    fixture.destroy();
  });

  it('keeps earlier pending copy once operations visible after a successful run', () => {
    const request = {...Platform.DIRECTION_TP_INT, types: ['BIKE'], trainerRoadSyncMode: 'COPY_ONCE'};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([{
          id: 1, requestJson: JSON.stringify(request),
          lastResultJson: JSON.stringify({failed: false, pendingCopyOnceOperations: 2}),
        }])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('2 Copy once operation(s) for these accounts remain pending');
    expect(fixture.nativeElement.textContent).toContain('possibly from another date');
    fixture.destroy();
  });

  it('requires new Mirror consent when switching to TrainingPeaks', () => {
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [
      {title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT},
      {title: 'TrainerRoad to TrainingPeaks', value: Platform.DIRECTION_TR_TP},
    ];
    fixture.detectChanges();
    fixture.componentInstance.formGroup.patchValue({trainerRoadSyncMode: 'MIRROR', allowStaleRemoval: true});
    fixture.componentInstance.formGroup.patchValue({direction: Platform.DIRECTION_TR_TP});
    fixture.componentInstance.directionChanged();
    fixture.detectChanges();

    expect(fixture.componentInstance.isReconciliationSupported(Platform.DIRECTION_TR_TP)).toBeTrue();
    expect(fixture.componentInstance.isMirrorBlocked()).toBeTrue();
    expect(fixture.nativeElement.textContent).toContain('a concurrent completion may still race');
    expect(fixture.nativeElement.textContent).toContain('TrainingPeaks account tier or timezone is unavailable');
    expect(fixture.nativeElement.textContent).toContain('keeps the existing TrainingPeaks planned time');
    expect(fixture.nativeElement.textContent).not.toContain('Not used when syncing to TrainingPeaks');
    fixture.destroy();
  });

  it('sends previewed unidentified dates when confirming Mirror', () => {
    const preview = {
      copied: 0, updated: 0, removed: 1, alreadySynced: 0, skipped: 0, filteredOut: 0,
      startDate: '2026-11-24', endDate: '2026-11-24',
      unidentifiedActivityDates: ['2026-11-24'],
      previewActions: [{action: 'REMOVE', date: '2026-11-24', name: 'Workout', trainerRoadId: '123', intervalsId: '456'}],
    };
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
      copyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(true)})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.componentInstance.trainingTypes = [{title: 'Ride', value: 'BIKE'}];
    fixture.detectChanges();
    fixture.componentInstance.formGroup.patchValue({trainerRoadSyncMode: 'MIRROR', allowStaleRemoval: true});

    fixture.componentInstance.today();

    expect(workoutClient.copyCalendarToCalendar).toHaveBeenCalled();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[8]).toEqual(preview.previewActions);
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[9]).toEqual(preview.unidentifiedActivityDates);
    fixture.destroy();
  });

  it('sends the optional move-note choice with both preview and confirmation', () => {
    const preview = {copied: 0, updated: 0, removed: 0, alreadySynced: 0, skipped: 0, filteredOut: 0,
      adopted: 0, trackedDates: 0, moveNotes: 1, startDate: '2026-11-25', endDate: '2026-12-23',
      previewActions: [{action: 'CREATE_MOVE_NOTE', date: '2026-11-26', name: 'Workout', intervalsId: '456',
        sourceAccount: 'tp', targetAccount: 'icu'}]};
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
      copyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
    };
    const dialog = {open: jasmine.createSpy().and.returnValue({afterClosed: () => of(true)})};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    component.formGroup.patchValue({copyOnceMoveNotes: true, allowCopyOnceSourceWrite: true});
    component.submit();
    expect(dialog.open.calls.mostRecent().args[1].data.allowCopyOnceSourceWrite).toBeTrue();
    expect(workoutClient.previewCalendarToCalendar.calls.mostRecent().args[8]).toBeTrue();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[10]).toBeTrue();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[11]).toBeTrue();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[8]).toEqual(preview.previewActions);
    fixture.destroy();
  });

  it('sends the full preview and only the selected Add Missing actions', () => {
    const actions = [
      {action: 'ADD', date: '2026-11-25', name: 'First', sourcePlatform: 'TRAINING_PEAKS', sourceId: '123', intervalsId: null},
      {action: 'ADD', date: '2026-11-25', name: 'Second', sourcePlatform: 'TRAINING_PEAKS', sourceId: '456', intervalsId: null},
    ];
    const preview = {copied: 2, updated: 0, removed: 0, alreadySynced: 0, skipped: 0, filteredOut: 0,
      startDate: '2026-11-25', endDate: '2026-11-25', previewActions: actions};
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
      copyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
    };
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of({selectedAddActions: [actions[1]]})})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    fixture.componentInstance.today();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[8]).toEqual(actions);
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[12]).toEqual([actions[1]]);
    fixture.destroy();
  });

  it('executes with a read-only source when the marker option is unchecked', () => {
    const preview = {copied: 1, updated: 0, removed: 0, alreadySynced: 0, skipped: 0, filteredOut: 0,
      startDate: '2026-11-25', endDate: '2026-12-23', previewActions: []};
    const workoutClient = {
      getScheduleRequests: () => of([]),
      previewCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
      copyCalendarToCalendar: jasmine.createSpy().and.returnValue(of(preview)),
    };
    const dialog = {open: jasmine.createSpy().and.returnValue({afterClosed: () => of(true)})};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: workoutClient},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    const component = fixture.componentInstance;
    component.directions = [{title: 'TrainingPeaks to Intervals', value: Platform.DIRECTION_TP_INT}];
    fixture.detectChanges();
    component.formGroup.patchValue({trainerRoadSyncMode: 'COPY_ONCE'});
    component.syncModeChanged();
    component.submit();
    expect(workoutClient.previewCalendarToCalendar).toHaveBeenCalled();
    expect(dialog.open.calls.mostRecent().args[1].data.allowCopyOnceSourceWrite).toBeFalse();
    expect(workoutClient.copyCalendarToCalendar).toHaveBeenCalled();
    expect(workoutClient.copyCalendarToCalendar.calls.mostRecent().args[11]).toBeFalse();
    fixture.destroy();
  });

  it('identifies unchanged workouts safely in the sync notification', () => {
    const response = {
      copied: 0, updated: 1, removed: 0, alreadySynced: 1, skipped: 0, filteredOut: 0,
      startDate: '2026-11-24', endDate: '2026-11-24',
      matchedWorkouts: [{date: '2026-11-24', name: '<Ride & recover>', trainerRoadId: '123'}],
      previewActions: [], unidentifiedActivityDates: [],
    };
    const notification = {success: jasmine.createSpy('success')};
    TestBed.configureTestingModule({
      imports: [CopyCalendarToCalendarComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {getAllPlatformInfo: () => of({}), getConfig: () => of({config: {copyOnceLookbackDays: "90", copyOnceLookaheadDays: "90"}})}},
        {provide: WorkoutClient, useValue: {
          getScheduleRequests: () => of([]),
          previewCalendarToCalendar: () => of(response),
          copyCalendarToCalendar: () => of(response),
        }},
        {provide: NotificationService, useValue: notification},
        {provide: MatDialog, useValue: {open: () => ({afterClosed: () => of(true)})}},
      ],
    });
    const fixture = TestBed.createComponent(CopyCalendarToCalendarComponent);
    fixture.componentInstance.directions = [{title: 'TrainerRoad to Intervals', value: Platform.DIRECTION_TR_INT}];
    fixture.detectChanges();
    fixture.componentInstance.formGroup.patchValue({trainerRoadSyncMode: 'MIRROR', allowStaleRemoval: true});

    fixture.componentInstance.today();

    expect(notification.success).toHaveBeenCalledOnceWith(jasmine.stringMatching(
      /Unchanged matches: 1<br>2026-11-24 - &lt;Ride &amp; recover&gt;/,
    ));
    expect(notification.success.calls.mostRecent().args[0]).not.toContain('TrainerRoad ID');
    fixture.destroy();
  });
});
