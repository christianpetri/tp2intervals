import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {WorkoutClient} from 'infrastructure/client/workout.client';
import {NotificationService} from 'infrastructure/notification.service';
import {TpCopyCalendarToLibraryComponent} from './tp-copy-calendar-to-library.component';

describe('TrainingPeaks calendar to library', () => {
  it('explains that copying creates a new library without a preview', () => {
    TestBed.configureTestingModule({
      imports: [TpCopyCalendarToLibraryComponent, NoopAnimationsModule],
      providers: [
        {provide: WorkoutClient, useValue: {}},
        {provide: NotificationService, useValue: {}},
      ],
    });
    const fixture = TestBed.createComponent(TpCopyCalendarToLibraryComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Each copy creates a new Intervals.icu plan or folder');
    expect(fixture.nativeElement.textContent).toContain('If copying fails, some changes may remain');
    expect(fixture.nativeElement.querySelector('button[type="submit"]').textContent).toContain('Copy to Intervals.icu');
    fixture.destroy();
  });
});
