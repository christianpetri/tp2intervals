import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {Router} from '@angular/router';
import {of, Subject, throwError} from 'rxjs';
import {ConfigData} from 'infrastructure/config-data';
import {ConfigurationClient} from 'infrastructure/client/configuration.client';
import {NotificationService} from 'infrastructure/notification.service';
import {canActivateHome} from 'app/home/can-activate-home';
import {ConfigurationComponent} from './configuration.component';

describe('ConfigurationComponent', () => {
  it('displays the TrainingPeaks tier and timezone returned by the connection test', () => {
    const client = {
      getConfig: () => of(new ConfigData({'training-peaks.auth-cookie': 'Production_tpAuth=test'})),
      testTrainingPeaksConnection: () => of({
        tokenValid: true, username: 'Example', isAthlete: true, isPremium: false, timeZone: 'Europe/Zurich',
      }),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: Router, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Testing clears cached TrainingPeaks account details');
    expect(fixture.nativeElement.textContent).toContain('Sync still uses the saved cookie');
    fixture.componentInstance.testTrainingPeaksConnection();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Account tier: Basic. Timezone: Europe/Zurich.');
    fixture.destroy();
  });

  it('saves TrainerRoad and TrainingPeaks without Intervals credentials, but rejects a partial pair', () => {
    const client = {
      getConfig: () => of(new ConfigData({
        'intervals.power-range': '0',
        'intervals.hr-range': '0',
        'intervals.pace-range': '0',
        'trainer-road.remove-html-tags': 'false',
        'general.debug-mode': 'false',
      })),
      updateConfig: jasmine.createSpy().and.returnValue(of({})),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: Router, useValue: {navigate: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    const form = fixture.componentInstance.formGroup;
    expect(form.controls['trainer-road.remove-html-tags'].value).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Remove HTML tags from description (recommended)');
    const calendarInput = fixture.nativeElement.querySelector('input[formControlName="trainer-road.calendar-feed"]') as HTMLInputElement;
    expect(calendarInput.type).toBe('password');
    expect(fixture.nativeElement.textContent).toContain('Use the separate calendar feed sync');
    form.patchValue({
      'trainer-road.auth-cookie': 'SharedTrainerRoadAuth=test',
      'trainer-road.calendar-feed': 'calendar-code',
      'training-peaks.auth-cookie': 'Production_tpAuth=test',
      'generic.scheduler-timezone': 'Europe/Zurich',
    });
    fixture.detectChanges();
    const save = fixture.nativeElement.querySelector('button[type="submit"]') as HTMLButtonElement;
    expect(save.disabled).toBeFalse();
    save.click();
    expect(client.updateConfig.calls.mostRecent().args[0].config['intervals.api-key']).toBeNull();
    expect(client.updateConfig.calls.mostRecent().args[0].config['intervals.athlete-id']).toBeNull();
    expect(client.updateConfig.calls.mostRecent().args[0].config['trainer-road.calendar-feed']).toBe('calendar-code');
    expect(client.updateConfig.calls.mostRecent().args[0].config['generic.scheduler-timezone']).toBe('Europe/Zurich');

    form.controls['intervals.api-key'].setValue('key');
    fixture.detectChanges();
    expect(save.disabled).toBeTrue();
    expect(fixture.nativeElement.textContent).toContain('Enter both an Intervals.icu API key and athlete ID');
    form.controls['intervals.athlete-id'].setValue('i123');
    fixture.detectChanges();
    expect(save.disabled).toBeFalse();
    fixture.destroy();
  });

  it('tests the entered Intervals credentials without saving and ignores stale responses', () => {
    const pending = new Subject<{ name: string | null }>();
    const client = {
      getConfig: () => of(new ConfigData({'intervals.api-key': 'key', 'intervals.athlete-id': 'i123'})),
      testIntervalsConnection: jasmine.createSpy().and.returnValues(
        pending,
        throwError(() => ({error: {message: 'Access denied'}})),
        of({name: 'Example Athlete', timezone: 'Europe/Zurich'}),
        of({name: null}),
      ),
      updateConfig: jasmine.createSpy(),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {}},
        {provide: Router, useValue: {}},
      ],
    });

    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.testIntervalsConnection();
    expect(client.testIntervalsConnection).toHaveBeenCalledOnceWith('key', 'i123');
    expect(component.intervalsTestInProgress).toBeTrue();
    component.formGroup.controls['intervals.athlete-id'].setValue('i456');
    pending.next({name: 'Old Athlete'});
    expect(component.intervalsTestResult).toBeNull();
    expect(component.intervalsTestInProgress).toBeFalse();
    component.testIntervalsConnection();
    expect(component.intervalsTestResult).toBe('Access denied');
    expect(component.intervalsTestSucceeded).toBeFalse();
    component.testIntervalsConnection();
    expect(component.intervalsTestResult).toBe('Connection verified — Intervals.icu account: Example Athlete. Athlete timezone: Europe/Zurich.');
    expect(component.intervalsTestSucceeded).toBeTrue();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.test-connection-result').textContent)
      .toContain('Connection verified — Intervals.icu account: Example Athlete.');
    component.testIntervalsConnection();
    expect(component.intervalsTestResult).toBe('Connection verified.');
    expect(client.updateConfig).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('tests the entered calendar link without saving and ignores stale responses', () => {
    const pending = new Subject<void>();
    const client = {
      getConfig: () => of(new ConfigData({'trainer-road.calendar-feed': 'old-code'})),
      testTrainerRoadCalendarConnection: jasmine.createSpy().and.returnValues(
        pending,
        throwError(() => ({error: {message: 'Calendar connection failed with HTTP 403.'}})),
        of(void 0),
      ),
      updateConfig: jasmine.createSpy(),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {}},
        {provide: Router, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    const component = fixture.componentInstance;
    component.testTrainerRoadCalendarConnection();
    expect(client.testTrainerRoadCalendarConnection).toHaveBeenCalledOnceWith('old-code');
    expect(component.calendarTestInProgress).toBeTrue();
    component.formGroup.controls['trainer-road.calendar-feed'].setValue('new-code');
    pending.next();
    expect(component.calendarTestResult).toBeNull();
    expect(component.calendarTestInProgress).toBeFalse();
    component.testTrainerRoadCalendarConnection();
    expect(component.calendarTestResult).toBe('Calendar connection failed with HTTP 403.');
    expect(component.calendarTestSucceeded).toBeFalse();
    component.testTrainerRoadCalendarConnection();
    expect(component.calendarTestResult).toContain('Calendar connection verified.');
    expect(component.calendarTestSucceeded).toBeTrue();
    expect(client.updateConfig).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('shows unsaved changes until the loaded or saved values are restored', () => {
    const save = new Subject<void>();
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {
          getConfig: () => of(new ConfigData({'intervals.athlete-id': 'i123'})),
          updateConfig: () => save,
        }},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: Router, useValue: {navigate: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    const input = fixture.nativeElement.querySelector('input[formControlName="intervals.athlete-id"]') as HTMLInputElement;
    const edit = (value: string) => {
      input.value = value;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    expect(fixture.nativeElement.querySelector('.unsaved-message')).toBeNull();
    edit('i456');
    expect(fixture.nativeElement.querySelector('.unsaved-message')).not.toBeNull();
    edit('i123');
    expect(fixture.nativeElement.querySelector('.unsaved-message')).toBeNull();
    edit('i456');
    fixture.componentInstance.onSubmit();
    edit('i789');
    save.next();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.unsaved-message')).not.toBeNull();
    edit('i456');
    expect(fixture.nativeElement.querySelector('.unsaved-message')).toBeNull();
    fixture.destroy();
  });

  it('keeps developer debug separate and warns before enabling it', () => {
    const client = {
      getConfig: () => of(new ConfigData({
        'general.debug-mode': 'true',
        'general.developer-debug-mode': 'false',
      })),
      updateConfig: jasmine.createSpy().and.returnValue(of({})),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: Router, useValue: {navigate: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    fixture.detectChanges();
    expect(fixture.componentInstance.formGroup.controls['general.debug-mode'].value).toBeTrue();
    expect(fixture.componentInstance.formGroup.controls['general.developer-debug-mode'].value).toBeFalse();
    expect(fixture.nativeElement.textContent).toContain('Use this first when troubleshooting');
    expect(fixture.nativeElement.textContent).toContain('investigating workout structure or an API change');
    expect(fixture.nativeElement.textContent).toContain('Field names are logged and can contain sensitive data');
    expect(fixture.nativeElement.textContent).toContain('turns off on restart');
    const options = fixture.nativeElement.querySelectorAll('.debug-option') as NodeListOf<HTMLElement>;
    expect(options.length).toBe(2);
    expect(options[0].classList.contains('debug-option-selected')).toBeTrue();
    expect(options[1].classList.contains('debug-option-selected')).toBeFalse();
    options[1].querySelector('label')!.click();
    fixture.detectChanges();
    expect(fixture.componentInstance.formGroup.controls['general.developer-debug-mode'].value).toBeTrue();
    expect(fixture.componentInstance.formGroup.controls['general.debug-mode'].value).toBeTrue();
    expect(options[1].classList.contains('debug-option-selected')).toBeTrue();
    fixture.componentInstance.formGroup.controls['general.developer-debug-mode'].setValue(false);
    fixture.componentInstance.formGroup.controls['general.debug-mode'].setValue(false);
    fixture.detectChanges();
    const logLocations = fixture.nativeElement.querySelector('details.log-location') as HTMLDetailsElement;
    expect(logLocations).not.toBeNull();
    expect(logLocations.open).toBeFalse();
    expect(logLocations.textContent).toContain('Normal application events are logged even when both debug modes are off');
    const locationItems = logLocations.querySelectorAll('li');
    locationItems.forEach(item => expect(item.textContent).toContain(': '));
    logLocations.querySelector('summary')!.click();
    expect(logLocations.open).toBeTrue();
    fixture.componentInstance.formGroup.controls['general.debug-mode'].setValue(true);
    fixture.componentInstance.formGroup.controls['general.developer-debug-mode'].setValue(true);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Logs can grow quickly');
    expect(fixture.nativeElement.textContent).toContain('turns off on restart');
    fixture.componentInstance.onSubmit();
    expect(client.updateConfig.calls.mostRecent().args[0].config['general.debug-mode']).toBeTrue();
    expect(client.updateConfig.calls.mostRecent().args[0].config['general.developer-debug-mode']).toBeTrue();
    fixture.destroy();
  });

  it('shows a retry after a load error and enables the form after recovery', () => {
    const client = {
      getConfig: jasmine.createSpy().and.returnValues(
        throwError(() => new Error('unavailable')),
        of(new ConfigData({'intervals.api-key': 'key', 'intervals.athlete-id': 'i123'})),
      ),
    };
    TestBed.configureTestingModule({
      imports: [ConfigurationComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: NotificationService, useValue: {}},
        {provide: Router, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(ConfigurationComponent);
    spyOn(fixture.componentInstance, 'listenTrainingPeaksCookie').and.callThrough();
    spyOn(fixture.componentInstance, 'listenTrainerRoadCookie').and.callThrough();
    fixture.detectChanges();

    expect(fixture.componentInstance.inProgress).toBeFalse();
    expect(fixture.nativeElement.querySelector('[role="alert"]').textContent).toContain('Could not load configuration');
    expect(fixture.nativeElement.querySelector('form')).toBeNull();
    fixture.nativeElement.querySelector('[role="alert"] button').click();
    fixture.detectChanges();

    expect(client.getConfig).toHaveBeenCalledTimes(2);
    expect(fixture.componentInstance.listenTrainingPeaksCookie).toHaveBeenCalledTimes(1);
    expect(fixture.componentInstance.listenTrainerRoadCookie).toHaveBeenCalledTimes(1);
    expect(fixture.componentInstance.loadError).toBeFalse();
    expect(fixture.nativeElement.querySelector('form')).not.toBeNull();
    expect(fixture.componentInstance.formGroup.controls['intervals.athlete-id'].value).toBe('i123');
    fixture.destroy();
  });
});

describe('configuration navigation', () => {
  it('allows configured platforms without Intervals and redirects an unconfigured user', () => {
    const client = {getConfig: jasmine.createSpy()};
    const router = {navigate: jasmine.createSpy()};
    TestBed.configureTestingModule({
      providers: [
        {provide: ConfigurationClient, useValue: client},
        {provide: Router, useValue: router},
      ],
    });
    const check = (values: {[key: string]: string}) => {
      client.getConfig.and.returnValue(of(new ConfigData(values)));
      let result: boolean | undefined;
      TestBed.runInInjectionContext(() => canActivateHome()).subscribe(value => result = value);
      return result;
    };
    expect(check({'trainer-road.auth-cookie': 'SharedTrainerRoadAuth=test', 'training-peaks.auth-cookie': 'Production_tpAuth=test'})).toBeTrue();
    expect(check({'intervals.api-key': 'key', 'intervals.athlete-id': 'i123'})).toBeTrue();
    expect(check({'intervals.api-key': 'key'})).toBeFalse();
    expect(check({})).toBeFalse();
    expect(router.navigate).toHaveBeenCalledWith(['/config']);
  });
});
