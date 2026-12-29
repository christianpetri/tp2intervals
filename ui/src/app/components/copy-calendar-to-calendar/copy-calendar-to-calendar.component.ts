import {Component, Inject, Input, OnDestroy, OnInit} from '@angular/core';
import {HttpErrorResponse} from '@angular/common/http';
import {FormBuilder, FormControl, FormGroup, FormsModule, ReactiveFormsModule, Validators} from "@angular/forms";
import {MatButtonModule} from "@angular/material/button";
import {MatFormFieldModule} from "@angular/material/form-field";
import {MatInputModule} from "@angular/material/input";
import {MatProgressBarModule} from "@angular/material/progress-bar";
import {MatDatepickerModule} from "@angular/material/datepicker";
import {MatNativeDateModule} from "@angular/material/core";
import {MatSnackBarModule} from "@angular/material/snack-bar";
import {MatSelectModule} from "@angular/material/select";
import {MatCheckboxModule} from "@angular/material/checkbox";
import {MatRadioModule} from "@angular/material/radio";
import {MAT_DIALOG_DATA, MatDialog, MatDialogActions, MatDialogClose, MatDialogContent, MatDialogTitle} from "@angular/material/dialog";
import {Platform} from "infrastructure/platform";
import {formatDate} from "utils/date-formatter";
import {MatDividerModule} from "@angular/material/divider";
import {DatePipe, NgIf} from "@angular/common";
import {ConfigurationClient} from "infrastructure/client/configuration.client";
import {catchError, EMPTY, filter, finalize, map, of, Subscription, switchMap, tap, throwError, timer} from "rxjs";
import {ConfigData} from "infrastructure/config-data";
import {WorkoutClient} from "infrastructure/client/workout.client";
import {NotificationService} from "infrastructure/notification.service";
import {MatTooltipModule} from "@angular/material/tooltip";
import {TrainingTypes} from "infrastructure/training-types";
import {describeSkippedWorkout, MatchedSyncWorkout, SyncPreviewDialogComponent} from "./sync-preview-dialog.component";

interface CalendarDirection {
  sourcePlatform: string;
  targetPlatform: string;
}

interface ScheduleConflict {
  id: number;
  message: string;
}

@Component({
  selector: 'schedule-conflict-dialog',
  standalone: true,
  imports: [MatDialogTitle, MatDialogContent, MatDialogActions, MatDialogClose, MatButtonModule],
  template: `
    <h2 mat-dialog-title>Not recommended: overlapping sync paths</h2>
    <mat-dialog-content>
      <p>You are scheduling {{platformTitle(data.direction.sourcePlatform)}} → {{platformTitle(data.direction.targetPlatform)}}.</p>
      <ul>
        @for (conflict of data.conflicts; track conflict.id) {
          <li>{{conflict.message}}</li>
        }
      </ul>
      <p>These jobs may create duplicates or conflicting changes. Mirror can update or remove workouts. Choose one sync path per workout.</p>
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button [mat-dialog-close]="false" cdkFocusInitial>Cancel</button>
      <button mat-raised-button color="primary" [mat-dialog-close]="true">Schedule anyway</button>
    </mat-dialog-actions>
  `,
})
export class ScheduleConflictDialogComponent {
  constructor(@Inject(MAT_DIALOG_DATA) public data: {direction: CalendarDirection, conflicts: ScheduleConflict[]}) {}

  platformTitle(platform: string): string {
    return Platform.getTitle(platform) ?? platform
  }
}

const COPY_ONCE_LOOKBACK_DAYS_KEY = 'copyOnceLookbackDays';
const COPY_ONCE_LOOKAHEAD_DAYS_KEY = 'copyOnceLookaheadDays';
const COPY_ONCE_DEFAULT_DAYS = 90;

@Component({
  selector: 'copy-calendar-to-calendar',
  standalone: true,
  imports: [
    FormsModule,
    MatButtonModule,
    MatFormFieldModule,
    MatInputModule,
    ReactiveFormsModule,
    MatProgressBarModule,
    MatDatepickerModule,
    MatNativeDateModule,
    MatSnackBarModule,
    MatSelectModule,
    MatCheckboxModule,
    MatRadioModule,
    MatDividerModule,
    NgIf,
    DatePipe,
    MatTooltipModule,
  ],
  templateUrl: './copy-calendar-to-calendar.component.html',
  styleUrl: './copy-calendar-to-calendar.component.scss'
})
export class CopyCalendarToCalendarComponent implements OnInit, OnDestroy {
  readonly Platform = Platform;
  readonly describeSkippedWorkout = describeSkippedWorkout;
  get todayDate(): Date {
    return new Date()
  }

  get tomorrowDate(): Date {
    const tomorrow = new Date()
    tomorrow.setDate(tomorrow.getDate() + 1)
    return tomorrow
  }

  @Input() trainingTypes: any[] = []
  @Input() selectedTrainingTypes = ['BIKE', 'VIRTUAL_BIKE']
  @Input() directions: any[] = []
  @Input() inProgress = false

  formGroup: FormGroup
  scheduleIntervalPreset = new FormControl('3', {nonNullable: true})
  customIntervalHours = new FormControl<number | null>(0, [
    Validators.required, Validators.min(0), Validators.max(24), Validators.pattern(/^\d+$/),
  ])
  customIntervalMinutes = new FormControl<number | null>(3, [
    Validators.required, Validators.min(0), Validators.max(59), Validators.pattern(/^\d+$/),
  ])
  platformsInfo: any
  scheduleRequests: any[] = []
  private schedulePoll?: Subscription
  copyOnceSettingsForm: FormGroup<{
    copyOnceLookbackDays: FormControl<number | null>;
    copyOnceLookaheadDays: FormControl<number | null>;
  }>
  copyOnceSettingsLoading = true
  copyOnceSettingsLoaded = false
  copyOnceSettingsLoadError = false
  copyOnceSettingsSaving = false
  private copyOnceSettingsNeedInitialSave = false
  private savedCopyOnceSettings: { lookback: string; lookahead: string } | null = null

  constructor(
    private formBuilder: FormBuilder,
    private configurationClient: ConfigurationClient,
    private workoutClient: WorkoutClient,
    private notificationService: NotificationService,
    private dialog: MatDialog,
  ) {
  }

  ngOnInit(): void {
    this.configurationClient.getAllPlatformInfo().subscribe(value => {
      this.platformsInfo = value
    })
    this.formGroup = this.getFormGroup();
    this.setDefaultScheduleInterval()
    if (this.isReconciliationSupported(this.formGroup.value.direction) && !this.isCalendarFeedSource(this.formGroup.value.direction)) {
      this.applyHorizon();
    }
    this.copyOnceSettingsForm = this.getCopyOnceSettingsForm();
    this.loadCopyOnceSettings();
    this.loadScheduleRequests().subscribe()
    this.schedulePoll = timer(30000, 30000).pipe(
      switchMap(() => this.loadScheduleRequests().pipe(
        catchError(error => error instanceof HttpErrorResponse ? EMPTY : throwError(() => error)),
      )),
    ).subscribe()
  }

  ngOnDestroy(): void {
    this.schedulePoll?.unsubscribe()
  }

  isCopyOnceSettingsVisible(): boolean {
    if (!this.formGroup) {
      return false;
    }

    const direction = this.formGroup.controls['direction'].value;
    return direction?.sourcePlatform === Platform.TRAINING_PEAKS.key
      && direction?.targetPlatform === Platform.INTERVALS.key
      && this.formGroup.controls['trainerRoadSyncMode'].value === 'COPY_ONCE';
  }

  hasUnsavedCopyOnceSettings(): boolean {
    if (!this.copyOnceSettingsLoaded || !this.savedCopyOnceSettings) {
      return false;
    }

    return this.copyOnceSettingsNeedInitialSave
      || String(this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKBACK_DAYS_KEY].value)
        !== this.savedCopyOnceSettings.lookback
      || String(this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKAHEAD_DAYS_KEY].value)
        !== this.savedCopyOnceSettings.lookahead;
  }

  isCopyOnceOperationBlocked(): boolean {
    return this.isCopyOnceSettingsVisible()
      && (
        this.copyOnceSettingsLoading
        || !this.copyOnceSettingsLoaded
        || this.copyOnceSettingsLoadError
        || this.copyOnceSettingsSaving
        || this.copyOnceSettingsForm.invalid
        || this.hasUnsavedCopyOnceSettings()
      );
  }

  saveCopyOnceSettings(): void {
    if (!this.copyOnceSettingsLoaded || this.copyOnceSettingsForm.invalid || this.copyOnceSettingsSaving) {
      this.copyOnceSettingsForm.markAllAsTouched();
      return;
    }

    const settings = this.copyOnceSettingsForm.getRawValue();
    const configData = new ConfigData({
      [COPY_ONCE_LOOKBACK_DAYS_KEY]: String(settings[COPY_ONCE_LOOKBACK_DAYS_KEY]),
      [COPY_ONCE_LOOKAHEAD_DAYS_KEY]: String(settings[COPY_ONCE_LOOKAHEAD_DAYS_KEY]),
    });

    this.copyOnceSettingsSaving = true;
    this.configurationClient.updateConfig(configData).pipe(
      finalize(() => this.copyOnceSettingsSaving = false)
    ).subscribe({
      next: () => {
        this.savedCopyOnceSettings = {
          lookback: String(settings[COPY_ONCE_LOOKBACK_DAYS_KEY]),
          lookahead: String(settings[COPY_ONCE_LOOKAHEAD_DAYS_KEY]),
        };
        this.copyOnceSettingsNeedInitialSave = false;
        this.copyOnceSettingsForm.markAsPristine();
        this.notificationService.success('Duplicate-check settings saved')
      },
      error: (error: HttpErrorResponse) => this.handleCopyOnceSettingsError(error),
    });
  }

  submit() {
    if (this.isReconciliationSupported(this.formGroup.value.direction)) this.applyHorizon()
    let startDate = formatDate(this.formGroup.controls['startDate'].value)
    let endDate = formatDate(this.formGroup.controls['endDate'].value)
    this.copyWorkouts(startDate, endDate);
  }

  today() {
    const direction = this.formGroup.value.direction
    if (this.isCalendarFeedSource(direction)) {
      this.inProgress = true
      this.workoutClient.calendarFeedToday(direction.targetPlatform).subscribe({
        next: date => this.copyWorkoutsForOneDay(date),
        error: error => {
          this.inProgress = false
          this.notificationService.error(error?.error?.message || "Could not determine today's calendar date.")
        },
      })
      return
    }
    this.copyWorkoutsForOneDay(formatDate(this.todayDate));
  }

  tomorrow() {
    this.copyWorkoutsForOneDay(formatDate(this.tomorrowDate));
  }

  scheduleToday() {
    if (this.isCopyOnceOperationBlocked()) return
    if (this.isScheduleIntervalInvalid()) return
    let startDate = null
    let endDate = null
    let direction = this.formGroup.value.direction
    let trainingTypes = this.formGroup.value.trainingTypes
    let skipSynced = this.formGroup.value.skipSynced
    let defaultStartTime = this.formGroup.value.defaultStartTime || null
    let trainerRoadSyncMode = this.isReconciliationSupported(direction) ? this.formGroup.value.trainerRoadSyncMode : null
    let allowStaleRemoval = trainerRoadSyncMode === 'MIRROR' && this.formGroup.value.allowStaleRemoval
    if (trainerRoadSyncMode === 'COPY_ONCE') skipSynced = true

    const intervalMinutes = this.scheduleIntervalPreset.value === 'custom'
      ? this.customIntervalTotalMinutes()
      : Number(this.scheduleIntervalPreset.value)
    if (intervalMinutes === null) return
    this.inProgress = true
    this.loadScheduleRequests().pipe(
      switchMap(() => {
        if (this.hasOverlappingSchedule(direction, trainingTypes)) return EMPTY
        const conflicts = this.scheduleConflicts(direction)
        if (!conflicts.length) return of(true)
        return this.dialog.open(ScheduleConflictDialogComponent, {data: {direction, conflicts}}).afterClosed().pipe(
          filter(confirmed => confirmed === true),
          switchMap(() => this.loadScheduleRequests()),
          switchMap(() => {
            if (this.hasOverlappingSchedule(direction, trainingTypes)) return EMPTY
            const confirmedIds = new Set(conflicts.map(conflict => conflict.id))
            if (this.scheduleConflicts(direction).some(conflict => !confirmedIds.has(conflict.id))) {
              this.notificationService.error('Scheduled jobs changed while confirming. Please review and try again.')
              return EMPTY
            }
            return of(true)
          }),
        )
      }),
      switchMap(() => trainerRoadSyncMode === 'COPY_ONCE'
        ? this.workoutClient.previewScheduledCopyOnce(trainingTypes, skipSynced, defaultStartTime, direction, intervalMinutes).pipe(
            switchMap(({preview, timezone, token}) =>
              this.dialog.open(SyncPreviewDialogComponent, {
                data: {...preview, trainerRoadSyncMode, sourcePlatform: direction.sourcePlatform,
                  targetPlatform: direction.targetPlatform, scheduling: true, scheduleTimezone: timezone,
                  copyOnceLookbackDays: this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKBACK_DAYS_KEY].value ?? 90,
                  copyOnceLookaheadDays: this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKAHEAD_DAYS_KEY].value ?? 90},
              }).afterClosed().pipe(
                filter(confirmed => confirmed === true),
                map(() => token),
              ),
            ),
          )
        : this.isCalendarFeedSource(direction)
          ? this.workoutClient.calendarFeedToday(direction.targetPlatform).pipe(
              switchMap(date => this.workoutClient.previewCalendarToCalendar(
                date, date, trainingTypes, skipSynced,
                defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, direction,
              )),
              switchMap(preview => this.dialog.open(SyncPreviewDialogComponent, {data: {
                ...preview, trainerRoadSyncMode, sourcePlatform: direction.sourcePlatform,
                targetPlatform: direction.targetPlatform, feedScheduling: true,
              }}).afterClosed().pipe(filter(confirmed => confirmed === true), map(() => null))),
              catchError(error => {
                this.notificationService.error(error?.error?.message || "Could not preview today's calendar feed.")
                return EMPTY
              }),
            )
          : of(null)),
      switchMap(token => this.workoutClient.scheduleCopyCalendarToCalendar(startDate, endDate, trainingTypes, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, direction, intervalMinutes, token)),
      tap(() => this.notificationService.success('Scheduled sync job')),
      switchMap(() => this.loadScheduleRequests().pipe(
        catchError(() => {
          this.notificationService.error('The job was scheduled, but the job list could not be refreshed. It will run until deleted.')
          return EMPTY
        }),
      )),
      finalize(() => this.inProgress = false)
    ).subscribe()
  }

  private hasOverlappingSchedule(direction: CalendarDirection, types: string[]): boolean {
    const overlapping = new Set<string>()
    for (const {request} of this.scheduleRequests) {
      if (request.sourcePlatform === direction.sourcePlatform && request.targetPlatform === direction.targetPlatform) {
        for (const type of request.types) {
          if (types.includes(type)) overlapping.add(type)
        }
      }
    }
    if (!overlapping.size) return false
    const names = this.mapTrainingTypesToTitles([...overlapping]).join(', ')
    this.notificationService.warning(`Already scheduled: ${names}. To add another job in this direction, please select different workout types or delete the existing job.`)
    return true
  }

  private scheduleConflicts(direction: CalendarDirection): ScheduleConflict[] {
    return this.scheduleRequests.flatMap(({id, request}) => {
      const reverse = request.sourcePlatform === direction.targetPlatform &&
        request.targetPlatform === direction.sourcePlatform
      const sameTarget = request.targetPlatform === direction.targetPlatform &&
        request.sourcePlatform !== direction.sourcePlatform
      if (!reverse && !sameTarget) return []
      const existing = `${this.sourcePlatformTitle(request)} → ${this.targetPlatformTitle(request)}`
      return [{
        id,
        message: reverse
          ? `${existing} is already scheduled in the opposite direction.`
          : `${existing} is already scheduled with ${this.sourcePlatformTitle(request)} as its source.`,
      }]
    })
  }

  isScheduleIntervalInvalid(): boolean {
    if (this.scheduleIntervalPreset.value !== 'custom') return false
    const total = this.customIntervalTotalMinutes()
    return this.customIntervalHours.invalid || this.customIntervalMinutes.invalid ||
      total === null || total < 3 || total > 1440
  }

  private customIntervalTotalMinutes(): number | null {
    const hours = this.customIntervalHours.value
    const minutes = this.customIntervalMinutes.value
    return hours === null || minutes === null ? null : hours * 60 + minutes
  }

  formatScheduleInterval(totalMinutes: number): string {
    const hours = Math.floor(totalMinutes / 60)
    const minutes = totalMinutes % 60
    const parts: string[] = []
    if (hours) parts.push(`${hours} ${hours === 1 ? 'hour' : 'hours'}`)
    if (minutes) parts.push(`${minutes} ${minutes === 1 ? 'minute' : 'minutes'}`)
    return parts.join(' ')
  }

  mapTrainingTypesToTitles(values) {
    return values.map(value => TrainingTypes.getTitle(value))
  }

  private copyWorkoutsForOneDay(date) {
    this.copyWorkouts(date, date)
  }

  private copyWorkouts(startDate, endDate) {
    if (this.isCopyOnceOperationBlocked()) return
    let direction = this.formGroup.value.direction
    let trainingTypes = this.formGroup.value.trainingTypes
    let skipSynced = this.formGroup.value.skipSynced
    let defaultStartTime = this.formGroup.value.defaultStartTime || null
    let trainerRoadSyncMode = this.isReconciliationSupported(direction) ? this.formGroup.value.trainerRoadSyncMode : null
    let allowStaleRemoval = trainerRoadSyncMode === 'MIRROR' && this.formGroup.value.allowStaleRemoval
    let copyOnceMoveNotes = trainerRoadSyncMode === 'COPY_ONCE' &&
      direction.sourcePlatform === Platform.TRAINING_PEAKS.key && direction.targetPlatform === Platform.INTERVALS.key &&
      this.formGroup.value.copyOnceMoveNotes
    const allowCopyOnceSourceWrite = trainerRoadSyncMode === 'COPY_ONCE' && this.formGroup.value.allowCopyOnceSourceWrite === true

    this.inProgress = true
    const execute = (expectedActions = null, expectedUnidentifiedActivityDates = null, selectedAddActions = null) => this.workoutClient.copyCalendarToCalendar(startDate, endDate, trainingTypes, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, direction, expectedActions, expectedUnidentifiedActivityDates, copyOnceMoveNotes, allowCopyOnceSourceWrite, selectedAddActions)
    const sync = trainerRoadSyncMode
      ? this.workoutClient.previewCalendarToCalendar(startDate, endDate, trainingTypes, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, direction, copyOnceMoveNotes).pipe(
          switchMap(preview => this.dialog.open(SyncPreviewDialogComponent, {data: {
            ...preview, trainerRoadSyncMode, sourcePlatform: direction.sourcePlatform, targetPlatform: direction.targetPlatform,
            trainingPeaksWarning: this.trainingPeaksWarning(direction, endDate),
            allowCopyOnceSourceWrite,
            copyOnceLookbackDays: this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKBACK_DAYS_KEY].value ?? 90,
            copyOnceLookaheadDays: this.copyOnceSettingsForm.controls[COPY_ONCE_LOOKAHEAD_DAYS_KEY].value ?? 90,
          }}).afterClosed().pipe(
            filter(confirmed => confirmed === true || (confirmed && Array.isArray(confirmed.selectedAddActions))),
            switchMap(confirmed => execute(preview.previewActions, preview.unidentifiedActivityDates ?? [],
              confirmed === true ? null : confirmed.selectedAddActions)),
          )),
        )
      : execute()
    sync.pipe(
      finalize(() => this.inProgress = false)
    ).subscribe((response) => {
      const escapeHtml = (value: string) => value.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
      const matches = (response.matchedWorkouts ?? []).map((workout: MatchedSyncWorkout) =>
        `<br>${escapeHtml(workout.date)} - ${escapeHtml(workout.name)}`
      ).join('');
      this.notificationService.success(
        `Copied: ${response.copied}${trainerRoadSyncMode === 'COPY_ONCE' ? `<br>Existing matches recorded: ${response.adopted ?? 0}<br>Workout dates saved locally: ${response.trackedDates ?? 0}<br>Move notes written: ${response.moveNotes ?? 0}` : ''}<br>${trainerRoadSyncMode === 'ADD_MISSING' ? 'Existing matches (not checked for changes)' : trainerRoadSyncMode === 'MIRROR' ? 'Unchanged matches' : 'Already synced'}: ${response.alreadySynced}${matches}${trainerRoadSyncMode ? `<br>Updated: ${response.updated}<br>Removed: ${response.removed}${response.skipped ? `<br>Skipped: ${response.skipped} (review manually)` : ''}` : ''}${response.unidentifiedActivityDates?.length ? `<br>${this.isCalendarFeedSource(direction) ? 'Unrecognized calendar entries' : 'Activities without workout IDs'} on ${response.unidentifiedActivityDates.join(', ')} require manual review.${!this.isCalendarFeedSource(direction) && trainerRoadSyncMode === 'MIRROR' && direction.targetPlatform !== Platform.INTERVALS.key ? ' Marked workouts may have been removed even if they correspond to these activities.' : ''}` : ''}<br>Filtered out by workout type: ${response.filteredOut}<br>From ${response.startDate} to ${response.endDate}`)
    })
  }

  isReconciliationSupported(direction: {sourcePlatform: string, targetPlatform: string}): boolean {
    return ([Platform.TRAINER_ROAD.key, Platform.TRAINER_ROAD_CALENDAR.key].includes(direction?.sourcePlatform) &&
      [Platform.INTERVALS.key, Platform.TRAINING_PEAKS.key].includes(direction?.targetPlatform)) ||
      this.isIntervalsTrainingPeaksPair(direction)
  }

  trainingPeaksWarning(direction: CalendarDirection, endDate: string | null, now: Date = new Date()): string | null {
    if (direction?.targetPlatform !== Platform.TRAINING_PEAKS.key || !endDate) return null
    const info = this.platformsInfo?.[Platform.TRAINING_PEAKS.key]
    if (info?.isPremium === true) return null
    if (info?.isPremium !== false || typeof info.timeZone !== 'string' || !info.timeZone) {
      return 'TrainingPeaks account tier or timezone is unavailable. Test the connection; future workout limits may apply.'
    }
    try {
      const parts = new Intl.DateTimeFormat('en-GB', {
        timeZone: info.timeZone, year: 'numeric', month: '2-digit', day: '2-digit',
      }).formatToParts(now)
      const value = (type: string) => Number(parts.find(part => part.type === type)?.value)
      const today = new Date(Date.UTC(value('year'), value('month') - 1, value('day'))).toISOString().slice(0, 10)
      return endDate > today
        ? `TrainingPeaks Basic may reject workouts after ${today} (today in ${info.timeZone}). The cutoff is unverified; review the preview before syncing.`
        : null
    } catch (error) {
      if (!(error instanceof RangeError)) throw error
      return 'TrainingPeaks timezone is invalid or unsupported. Test the connection; future workout limits may apply.'
    }
  }

  get trainingPeaksRangeWarning(): string | null {
    const direction = this.formGroup?.value.direction
    const date = this.isCalendarFeedSource(direction) ? this.todayDate : this.formGroup?.controls['endDate']?.value
    return date instanceof Date && !isNaN(date.getTime())
      ? this.trainingPeaksWarning(direction, formatDate(date))
      : null
  }

  isIntervalsTrainingPeaksPair(direction: {sourcePlatform: string, targetPlatform: string}): boolean {
    return [direction?.sourcePlatform, direction?.targetPlatform].includes(Platform.INTERVALS.key) &&
      [direction?.sourcePlatform, direction?.targetPlatform].includes(Platform.TRAINING_PEAKS.key)
  }

  isTrainerRoadSource(direction: {sourcePlatform: string}): boolean {
    return direction?.sourcePlatform === Platform.TRAINER_ROAD.key
  }

  isCalendarFeedSource(direction: {sourcePlatform: string}): boolean {
    return direction?.sourcePlatform === Platform.TRAINER_ROAD_CALENDAR.key
  }

  sourcePlatformTitle(direction: {sourcePlatform: string}): string {
    return Platform.getTitle(direction?.sourcePlatform) ?? direction?.sourcePlatform ?? ''
  }

  targetPlatformTitle(direction: {targetPlatform: string}): string {
    return Platform.getTitle(direction?.targetPlatform) ?? direction?.targetPlatform ?? ''
  }

  sourceTimePriority(direction: {sourcePlatform: string}): string {
    const source = this.sourcePlatformTitle(direction)
    return `${source}${source.endsWith('s') ? "'" : "'s"} time takes priority`
  }

  isMirrorBlocked(): boolean {
    return this.isReconciliationSupported(this.formGroup.value.direction) &&
      this.formGroup.value.trainerRoadSyncMode === 'MIRROR' && !this.formGroup.value.allowStaleRemoval
  }

  applyHorizon(): void {
    const days = Number(this.formGroup.value.horizon)
    if (!days) return
    const start = new Date()
    const end = new Date(start)
    end.setDate(end.getDate() + days - 1)
    this.formGroup.patchValue({startDate: start, endDate: end})
  }

  directionChanged(): void {
    this.formGroup.patchValue({allowStaleRemoval: false, copyOnceMoveNotes: false, allowCopyOnceSourceWrite: false})
    if (this.isCalendarFeedSource(this.formGroup.value.direction)) {
      this.formGroup.patchValue({trainerRoadSyncMode: 'MIRROR'})
    }
    if (!this.isIntervalsTrainingPeaksPair(this.formGroup.value.direction) &&
      this.formGroup.value.trainerRoadSyncMode === 'COPY_ONCE') {
      this.formGroup.patchValue({trainerRoadSyncMode: 'ADD_MISSING'})
    }
    this.setDefaultScheduleInterval()
    if (this.isReconciliationSupported(this.formGroup.value.direction) && !this.isCalendarFeedSource(this.formGroup.value.direction)) this.applyHorizon()
  }

  private setDefaultScheduleInterval(): void {
    this.scheduleIntervalPreset.setValue(this.isIntervalsTrainingPeaksPair(this.formGroup.value.direction) ? '60' : '3')
  }

  syncModeChanged(): void {
    if (this.formGroup.value.trainerRoadSyncMode !== 'MIRROR') {
      this.formGroup.patchValue({allowStaleRemoval: false})
    }
    if (this.formGroup.value.trainerRoadSyncMode !== 'COPY_ONCE') {
      this.formGroup.patchValue({copyOnceMoveNotes: false, allowCopyOnceSourceWrite: false})
    }
  }

  private getFormGroup() {
    return this.formBuilder.group({
      direction: [this.directions[0].value, Validators.required],
      trainingTypes: [this.selectedTrainingTypes, Validators.required],
      startDate: [this.todayDate, Validators.required],
      endDate: [this.tomorrowDate, Validators.required],
      skipSynced: [true, Validators.required],
      trainerRoadSyncMode: [this.isCalendarFeedSource(this.directions[0].value) ? 'MIRROR' : 'ADD_MISSING', Validators.required],
      allowStaleRemoval: [false],
      copyOnceMoveNotes: [false],
      allowCopyOnceSourceWrite: [false],
      horizon: ['2', Validators.required],
      defaultStartTime: [null, Validators.pattern('^([01][0-9]|2[0-3]):[0-5][0-9]$')],
    })
  }

  private getCopyOnceSettingsForm(): FormGroup<{
    copyOnceLookbackDays: FormControl<number | null>;
    copyOnceLookaheadDays: FormControl<number | null>;
  }> {
    const dayValidators = [
      Validators.required,
      Validators.min(1),
      Validators.max(365),
      Validators.pattern(/^\d+$/),
    ];

    return new FormGroup({
      copyOnceLookbackDays: this.formBuilder.control(COPY_ONCE_DEFAULT_DAYS, dayValidators),
      copyOnceLookaheadDays: this.formBuilder.control(COPY_ONCE_DEFAULT_DAYS, dayValidators),
    });
  }

  private loadCopyOnceSettings(): void {
    this.copyOnceSettingsLoading = true;
    this.configurationClient.getConfig().pipe(
      finalize(() => this.copyOnceSettingsLoading = false)
    ).subscribe({
      next: configuration => {
        const savedLookback = configuration.config[COPY_ONCE_LOOKBACK_DAYS_KEY];
        const savedLookahead = configuration.config[COPY_ONCE_LOOKAHEAD_DAYS_KEY];
        const lookback = this.toCopyOnceSettingControlValue(savedLookback);
        const lookahead = this.toCopyOnceSettingControlValue(savedLookahead);

        this.copyOnceSettingsForm.patchValue({
          [COPY_ONCE_LOOKBACK_DAYS_KEY]: lookback,
          [COPY_ONCE_LOOKAHEAD_DAYS_KEY]: lookahead,
        }, {emitEvent: false});
        this.savedCopyOnceSettings = {
          lookback: String(lookback),
          lookahead: String(lookahead),
        };
        this.copyOnceSettingsNeedInitialSave = savedLookback == null || savedLookahead == null;
        this.copyOnceSettingsLoaded = true;
        this.copyOnceSettingsLoadError = false;
      },
      error: (error: HttpErrorResponse) => {
        this.copyOnceSettingsLoaded = false;
        this.copyOnceSettingsLoadError = true;
        this.notificationService.error(this.copyOnceSettingsErrorMessage(error))
      },
    });
  }

  private toCopyOnceSettingControlValue(value: string | boolean | null | undefined): number | null {
    if (value == null) {
      return COPY_ONCE_DEFAULT_DAYS;
    }

    if (typeof value !== 'string') {
      return null;
    }

    return /^\d+$/.test(value) ? Number(value) : null;
  }

  private handleCopyOnceSettingsError(error: HttpErrorResponse): void {
    const message = this.copyOnceSettingsErrorMessage(error);
    const settingKeys = [COPY_ONCE_LOOKBACK_DAYS_KEY, COPY_ONCE_LOOKAHEAD_DAYS_KEY];
    const matchingKeys = settingKeys.filter(key => message.includes(key));

    if (matchingKeys.length === 0) {
      this.notificationService.error(message);
      return;
    }

    matchingKeys.forEach(key => {
      const control = this.copyOnceSettingsForm.controls[key];
      control.setErrors({...control.errors, server: true});
      control.markAsTouched();
    });
  }

  private copyOnceSettingsErrorMessage(error: HttpErrorResponse): string {
    return error.error?.message ?? error.message ?? 'Could not load or save duplicate-check settings';
  }

  private loadScheduleRequests() {
    return this.workoutClient.getScheduleRequests().pipe(
      tap(values => {
          this.scheduleRequests = values.map(value => {
            return {id: value.id, request: JSON.parse(value.requestJson), lastResult: value.lastResultJson ? JSON.parse(value.lastResultJson) : null}
          })
        }
      )
    )
  }

  deleteJob(jobId: any) {
    this.inProgress = true
    this.workoutClient.deleteScheduleRequest(jobId).pipe(
      tap(() => this.notificationService.success('Deleted job')),
      switchMap(() => this.loadScheduleRequests().pipe(
        catchError(() => {
          this.notificationService.error('The job was deleted, but the job list could not be refreshed.')
          return EMPTY
        }),
      )),
      finalize(() => this.inProgress = false)
    ).subscribe()
  }
}
