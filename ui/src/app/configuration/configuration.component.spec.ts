import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {Router} from '@angular/router';
import {of, Subject, throwError} from 'rxjs';
import {ConfigData} from 'infrastructure/config-data';
import {ConfigurationClient} from 'infrastructure/client/configuration.client';
import {NotificationService} from 'infrastructure/notification.service';
import {ConfigurationComponent} from './configuration.component';

describe('ConfigurationComponent', () => {
  it('tests the entered Intervals credentials without saving and ignores stale responses', () => {
    const pending = new Subject<{ name: string | null }>();
    const client = {
      getConfig: () => of(new ConfigData({'intervals.api-key': 'key', 'intervals.athlete-id': 'i123'})),
      testIntervalsConnection: jasmine.createSpy().and.returnValues(
        pending,
        throwError(() => ({error: {message: 'Access denied'}})),
        of({name: 'Example Athlete'}),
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
    expect(component.intervalsTestResult).toBe('Connection verified — Intervals.icu account: Example Athlete.');
    expect(component.intervalsTestSucceeded).toBeTrue();
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('.test-connection-result').textContent)
      .toContain('Connection verified — Intervals.icu account: Example Athlete.');
    component.testIntervalsConnection();
    expect(component.intervalsTestResult).toBe('Connection verified.');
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
