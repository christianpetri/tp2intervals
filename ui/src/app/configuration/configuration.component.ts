import {Component, OnInit} from '@angular/core';
import {FormBuilder, FormGroup, ReactiveFormsModule, ValidatorFn, Validators} from '@angular/forms';
import {ConfigData} from 'infrastructure/config-data';
import {Router} from '@angular/router';
import {MatFormFieldModule} from "@angular/material/form-field";
import {MatInputModule} from "@angular/material/input";
import {MatButtonModule} from "@angular/material/button";
import {finalize} from "rxjs";
import {MatProgressBarModule} from "@angular/material/progress-bar";
import {NgIf} from "@angular/common";
import {MatSnackBarModule} from "@angular/material/snack-bar";
import {NotificationService} from "infrastructure/notification.service";
import {MatCheckboxModule} from "@angular/material/checkbox";
import {ConfigurationClient, TrainingPeaksConnectionTestResponse} from "infrastructure/client/configuration.client";
import {MatOptionModule} from "@angular/material/core";
import {MatSelectModule} from "@angular/material/select";
import {MatExpansionModule} from "@angular/material/expansion";
import {MatTooltipModule} from "@angular/material/tooltip";

const intervalsCredentialsValidator: ValidatorFn = control => {
  const apiKey = control.get(['intervals.api-key'])?.value;
  const athleteId = control.get(['intervals.athlete-id'])?.value;
  const hasApiKey = typeof apiKey === 'string' && apiKey.trim().length > 0;
  const hasAthleteId = typeof athleteId === 'string' && athleteId.trim().length > 0;
  return hasApiKey === hasAthleteId ? null : {incompleteIntervalsCredentials: true};
};

@Component({
  selector: 'app-configuration',
  standalone: true,
  imports: [
    ReactiveFormsModule,
    MatFormFieldModule,
    MatInputModule,
    MatButtonModule,
    MatProgressBarModule,
    MatSnackBarModule,
    NgIf,
    MatCheckboxModule,
    MatOptionModule,
    MatSelectModule,
    MatExpansionModule,
    MatTooltipModule
  ],
  templateUrl: './configuration.component.html',
  styleUrl: './configuration.component.scss'
})
export class ConfigurationComponent implements OnInit {
  formGroup: FormGroup = this.formBuilder.group({
    'intervals.api-key': [null],
    'intervals.athlete-id': [null],
    'intervals.power-range': [null, [Validators.required, Validators.min(0), Validators.max(100)]],
    'intervals.hr-range': [null, [Validators.required, Validators.min(0), Validators.max(100)]],
    'intervals.pace-range': [null, [Validators.required, Validators.min(0), Validators.max(100)]],
    'training-peaks.auth-cookie': [null, [Validators.pattern('^Production_tpAuth=[a-zA-Z0-9-_]*$')]],
    'trainer-road.auth-cookie': [null, [Validators.pattern('^SharedTrainerRoadAuth=.*$')]],
    'trainer-road.calendar-feed': [''],
    'trainer-road.remove-html-tags': [null, Validators.required],
    'general.debug-mode': [null, Validators.required],
    'general.developer-debug-mode': [false],
    'generic.scheduler-timezone': [''],
  }, {validators: intervalsCredentialsValidator});

  inProgress = false;
  loadError = false;
  configLoaded = false;
  intervalsTestInProgress = false;
  intervalsTestResult: string | null = null;
  intervalsTestSucceeded = false;
  trainerRoadTestInProgress = false;
  trainerRoadTestResult: string | null = null;
  trainerRoadTestSucceeded = false;
  calendarTestInProgress = false;
  calendarTestResult: string | null = null;
  calendarTestSucceeded = false;
  trainingPeaksTestInProgress = false;
  trainingPeaksTestResult: string | null = null;
  trainingPeaksTestSucceeded = false;
  private trainerRoadTestRequestId = 0;
  private calendarTestRequestId = 0;
  private trainingPeaksTestRequestId = 0;
  private intervalsTestRequestId = 0;
  private savedValues: Record<string, unknown> | null = null;

  constructor(
    private router: Router,
    private formBuilder: FormBuilder,
    private configClient: ConfigurationClient,
    private notificationService: NotificationService
  ) {
  }

  ngOnInit(): void {
    this.listenIntervalsCredentials()
    this.listenTrainingPeaksCookie()
    this.listenTrainerRoadCookie()
    this.formGroup.controls['trainer-road.calendar-feed'].valueChanges.subscribe(() => {
      ++this.calendarTestRequestId;
      this.calendarTestInProgress = false;
      this.calendarTestSucceeded = false;
      this.calendarTestResult = null;
    })
    this.loadConfig()
  }

  testIntervalsConnection(): void {
    const apiKey = this.formGroup.controls['intervals.api-key'];
    const athleteId = this.formGroup.controls['intervals.athlete-id'];
    apiKey.markAsTouched();
    athleteId.markAsTouched();
    if (typeof apiKey.value !== 'string' || !apiKey.value.trim() ||
        typeof athleteId.value !== 'string' || !athleteId.value.trim()) {
      this.intervalsTestResult = 'Enter an Intervals.icu API key and athlete ID.';
      this.intervalsTestSucceeded = false;
      return;
    }
    const requestId = ++this.intervalsTestRequestId;
    this.intervalsTestInProgress = true;
    this.configClient.testIntervalsConnection(apiKey.value, athleteId.value).subscribe({
      next: (response) => {
        if (requestId !== this.intervalsTestRequestId) return;
        this.intervalsTestInProgress = false;
        this.intervalsTestSucceeded = true;
        this.intervalsTestResult = response?.name
          ? `Connection verified — Intervals.icu account: ${response.name}.`
          : 'Connection verified.';
        if (response?.timezone) this.intervalsTestResult += ` Athlete timezone: ${response.timezone}.`;
      },
      error: (error) => {
        if (requestId !== this.intervalsTestRequestId) return;
        this.intervalsTestInProgress = false;
        this.intervalsTestSucceeded = false;
        this.intervalsTestResult = error?.error?.message || 'Connection failed.';
      },
    });
  }

  private listenIntervalsCredentials(): void {
    for (const key of ['intervals.api-key', 'intervals.athlete-id']) {
      this.formGroup.controls[key].valueChanges.subscribe(() => {
        ++this.intervalsTestRequestId;
        this.intervalsTestInProgress = false;
        this.intervalsTestSucceeded = false;
        this.intervalsTestResult = null;
      });
    }
  }

  get hasUnsavedChanges(): boolean {
    const savedValues = this.savedValues;
    if (!savedValues) return false;
    const currentValues = this.formGroup.getRawValue();
    return Object.keys(savedValues).some(key => currentValues[key] !== savedValues[key]);
  }

  loadConfig(): void {
    this.inProgress = true
    this.loadError = false
    this.configClient.getConfig().pipe(finalize(() => this.inProgress = false)).subscribe({
      next: config => {
        this.formGroup.patchValue(config.config)
        this.savedValues = this.formGroup.getRawValue()
        this.configLoaded = true
      },
      error: () => this.loadError = true,
    });
  }

  onSubmit(): void {
    this.inProgress = true
    const submittedValues = this.formGroup.getRawValue();
    let newConfiguration = new ConfigData(submittedValues);

    this.configClient.updateConfig(newConfiguration).pipe(
      finalize(() => this.inProgress = false)
    ).subscribe(() => {
      this.savedValues = submittedValues
      this.notificationService.success('Configuration successfully saved')
      this.router.navigate(['/home']);
    });
  }

  testTrainerRoadConnection(): void {
    const control = this.formGroup.controls['trainer-road.auth-cookie'];
    const requestId = ++this.trainerRoadTestRequestId
    this.testCookie(
      control,
      (cookie) => this.configClient.testTrainerRoadConnection(cookie),
      (response: any) => `Connection verified — TrainerRoad account: ${response.username}.`,
      () => {
        this.trainerRoadTestInProgress = true
      },
      (value: string, succeeded: boolean) => {
        if (requestId !== this.trainerRoadTestRequestId) return
        this.trainerRoadTestInProgress = false
        this.trainerRoadTestSucceeded = succeeded
        this.trainerRoadTestResult = value
      },
      'Enter a valid SharedTrainerRoadAuth cookie.',
    )
  }

  testTrainerRoadCalendarConnection(): void {
    const value = this.formGroup.controls['trainer-road.calendar-feed'].value;
    if (typeof value !== 'string' || !value.trim()) {
      this.calendarTestSucceeded = false;
      this.calendarTestResult = 'Enter a TrainerRoad calendar URL or calendar code.';
      return;
    }
    const requestId = ++this.calendarTestRequestId;
    this.calendarTestInProgress = true;
    this.calendarTestResult = null;
    this.configClient.testTrainerRoadCalendarConnection(value).subscribe({
      next: () => {
        if (requestId !== this.calendarTestRequestId) return;
        this.calendarTestInProgress = false;
        this.calendarTestSucceeded = true;
        this.calendarTestResult = 'Calendar connection verified. Save settings to use this feed.';
      },
      error: error => {
        if (requestId !== this.calendarTestRequestId) return;
        this.calendarTestInProgress = false;
        this.calendarTestSucceeded = false;
        this.calendarTestResult = error?.error?.message || 'Calendar connection failed.';
      },
    });
  }

  testTrainingPeaksConnection(): void {
    const control = this.formGroup.controls['training-peaks.auth-cookie'];
    const requestId = ++this.trainingPeaksTestRequestId
    this.testCookie(
      control,
      (cookie) => this.configClient.testTrainingPeaksConnection(cookie),
      (response: TrainingPeaksConnectionTestResponse) => response.tokenValid
        ? (response.username
          ? `Connection verified — TrainingPeaks account: ${response.username}.`
          : 'Connection verified — TrainingPeaks token is valid.') +
          ` Account tier: ${response.isPremium === true ? 'Premium' : response.isPremium === false ? 'Basic' : 'unknown'}.` +
          ` Timezone: ${response.timeZone || 'not reported'}.`
        : 'TrainingPeaks token validation failed.',
      () => {
        this.trainingPeaksTestInProgress = true
      },
      (value: string, succeeded: boolean) => {
        if (requestId !== this.trainingPeaksTestRequestId) return
        this.trainingPeaksTestInProgress = false
        this.trainingPeaksTestSucceeded = succeeded
        this.trainingPeaksTestResult = value
      },
      'Enter a valid Production_tpAuth cookie.',
    )
  }

  private testCookie(
    control: any,
    testRequest: (cookie: string) => any,
    successMessage: (response: any) => string,
    start: () => void,
    finish: (message: string, succeeded: boolean) => void,
    invalidMessage: string,
  ): void {
    control.markAsTouched();
    if (control.invalid || !control.value) {
      finish(invalidMessage, false)
      return
    }
    start()
    const submittedCookie = control.value
    testRequest(submittedCookie).subscribe({
      next: (response: any) => {
        if (control.value !== submittedCookie) return
        const message = successMessage(response)
        finish(message, true)
        this.notificationService.success(message)
      },
      error: (error: any) => {
        if (control.value !== submittedCookie) return
        const message = error?.error?.message || 'Connection failed.'
        finish(message, false)
        this.notificationService.error(message)
      }
    })
  }

  listenTrainerRoadCookie() {
    this.formGroup.controls['trainer-road.auth-cookie'].valueChanges.subscribe(value => {
      ++this.trainerRoadTestRequestId
      this.trainerRoadTestResult = null
      this.trainerRoadTestInProgress = false
      this.trainerRoadTestSucceeded = false
      if (typeof value !== 'string') return
      let split = value.split('SharedTrainerRoadAuth=');
      if (split.length != 2) {
        return
      }
      let splitValue = split[1].split(';')[0]
      let newValue = `SharedTrainerRoadAuth=${splitValue}`
      if (value === newValue) {
        return;
      }
      this.formGroup.controls['trainer-road.auth-cookie'].setValue(newValue)
    })
  }

  listenTrainingPeaksCookie() {
    this.formGroup.controls['training-peaks.auth-cookie'].valueChanges.subscribe(value => {
      ++this.trainingPeaksTestRequestId
      this.trainingPeaksTestResult = null
      this.trainingPeaksTestInProgress = false
      this.trainingPeaksTestSucceeded = false
      if (typeof value !== 'string') return
      let split = value.split('Production_tpAuth=');
      if (split.length != 2) {
        return
      }
      let splitValue = split[1].split(';')[0]
      let newValue = `Production_tpAuth=${splitValue}`
      if (value === newValue) {
        return;
      }
      this.formGroup.controls['training-peaks.auth-cookie'].setValue(newValue)
    })
  }
}
