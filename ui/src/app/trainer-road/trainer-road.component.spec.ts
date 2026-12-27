import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {MatDialog} from '@angular/material/dialog';
import {of, Subject} from 'rxjs';
import {ConfigurationClient} from 'infrastructure/client/configuration.client';
import {LibraryClient} from 'infrastructure/client/library-client.service';
import {WorkoutClient} from 'infrastructure/client/workout.client';
import {NotificationService} from 'infrastructure/notification.service';
import {Platform} from 'infrastructure/platform';
import {TrainerRoadComponent} from './trainer-road.component';

describe('TrainerRoadComponent', () => {
  it('does not load the Intervals library until its panel is opened', () => {
    const libraries = new Subject<unknown[]>();
    const libraryClient = {getLibraries: jasmine.createSpy().and.returnValue(libraries)};
    TestBed.configureTestingModule({
      imports: [TrainerRoadComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {
          platformInfo: () => of({isValid: true}),
          getAllPlatformInfo: () => of({}),
          getConfig: () => of({config: {copyOnceLookbackDays: '90', copyOnceLookaheadDays: '90'}}),
        }},
        {provide: LibraryClient, useValue: libraryClient},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(TrainerRoadComponent);
    fixture.detectChanges();

    expect(libraryClient.getLibraries).not.toHaveBeenCalled();
    const headers = fixture.nativeElement.querySelectorAll('mat-expansion-panel-header') as NodeListOf<HTMLElement>;
    const libraryHeader = Array.from(headers).find(
      header => header.querySelector('mat-panel-title')?.textContent?.trim() === 'Copy workout',
    );
    expect(libraryHeader).toBeDefined();
    libraryHeader?.click();
    fixture.detectChanges();
    expect(libraryHeader?.getAttribute('aria-expanded')).toBe('true');
    expect(libraryClient.getLibraries).toHaveBeenCalledOnceWith(Platform.INTERVALS.key);
    libraries.next([]);
    libraries.complete();
    fixture.destroy();
  });

  it('explains that copying calendar workouts creates a new library without a preview', () => {
    TestBed.configureTestingModule({
      imports: [TrainerRoadComponent, NoopAnimationsModule],
      providers: [
        {provide: ConfigurationClient, useValue: {
          platformInfo: () => of({isValid: true}),
          getAllPlatformInfo: () => of({}),
          getConfig: () => of({config: {}}),
        }},
        {provide: WorkoutClient, useValue: {getScheduleRequests: () => of([])}},
        {provide: NotificationService, useValue: {}},
        {provide: MatDialog, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(TrainerRoadComponent);
    fixture.detectChanges();
    const panel = Array.from(fixture.nativeElement.querySelectorAll('mat-expansion-panel') as NodeListOf<HTMLElement>)
      .find(element => element.querySelector('mat-panel-title')?.textContent?.trim() === 'Copy planned workouts to library')!;
    panel.querySelector<HTMLElement>('mat-expansion-panel-header')!.click();
    fixture.detectChanges();
    expect(panel.textContent).toContain('Each copy creates a new Intervals.icu plan or folder');
    expect(panel.textContent).toContain('If copying fails, some changes may remain');
    expect(panel.querySelector('button[type="submit"]')?.textContent).toContain('Copy to Intervals.icu');
    fixture.destroy();
  });
});
