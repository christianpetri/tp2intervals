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
});
