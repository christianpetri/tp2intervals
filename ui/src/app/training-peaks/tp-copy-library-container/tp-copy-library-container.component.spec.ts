import {TestBed} from '@angular/core/testing';
import {NoopAnimationsModule} from '@angular/platform-browser/animations';
import {MAT_DIALOG_DATA, MatDialog, MatDialogRef} from '@angular/material/dialog';
import {of} from 'rxjs';
import {ConfigurationClient} from 'infrastructure/client/configuration.client';
import {LibraryClient} from 'infrastructure/client/library-client.service';
import {NotificationService} from 'infrastructure/notification.service';
import {TpCopyLibraryContainerComponent} from './tp-copy-library-container.component';
import {TpCopyPlanWarningDialogComponent} from './tp-copy-plan-warning-dialog/tp-copy-plan-warning-dialog.component';

describe('TrainingPeaks library copy', () => {
  it('explains source-side plan changes and requires confirmation for a large plan', () => {
    const plan = {name: 'Large plan', isPlan: true, workoutsAmount: 120};
    const folder = {name: 'Folder', isPlan: false, workoutsAmount: 0};
    const library = {
      getLibraries: () => of([plan, folder]),
      copyLibraryContainer: jasmine.createSpy().and.returnValue(of({planName: 'Copy', workouts: 120})),
    };
    const dialog = {open: jasmine.createSpy().and.returnValues(
      {afterClosed: () => of(false)},
      {afterClosed: () => of(true)},
    )};
    TestBed.configureTestingModule({
      imports: [TpCopyLibraryContainerComponent, NoopAnimationsModule],
      providers: [
        {provide: LibraryClient, useValue: library},
        {provide: ConfigurationClient, useValue: {getConfig: () => of({config: {}})}},
        {provide: NotificationService, useValue: {success: () => {}}},
        {provide: MatDialog, useValue: dialog},
      ],
    });
    const fixture = TestBed.createComponent(TpCopyLibraryContainerComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('TrainingPeaks plan or folder');
    expect(fixture.nativeElement.textContent).toContain('No preview is shown');
    expect(fixture.nativeElement.textContent).toContain('If copying fails, some changes may remain');
    expect(fixture.nativeElement.querySelector('button[type="submit"]').textContent).toContain('Copy to Intervals.icu');
    fixture.componentInstance.formGroup.controls['plan'].setValue(folder);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('Some folder workouts may be skipped if conversion fails');
    fixture.componentInstance.formGroup.controls['plan'].setValue(plan);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('a plan may be temporarily applied to your TrainingPeaks calendar');
    expect(fixture.nativeElement.textContent).toContain('Existing calendar workouts in that period may also be copied');
    fixture.componentInstance.copyPlanSubmit();
    expect(library.copyLibraryContainer).not.toHaveBeenCalled();
    fixture.componentInstance.copyPlanSubmit();
    expect(library.copyLibraryContainer).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('describes the selected item and focuses cancel in the large-copy warning', () => {
    TestBed.configureTestingModule({
      imports: [TpCopyPlanWarningDialogComponent],
      providers: [
        {provide: MAT_DIALOG_DATA, useValue: {workoutsAmount: 120}},
        {provide: MatDialogRef, useValue: {close: () => {}}},
      ],
    });
    const fixture = TestBed.createComponent(TpCopyPlanWarningDialogComponent);
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('The selected item contains 120 workouts');
    expect(fixture.nativeElement.textContent).toContain('Copy to Intervals.icu');
    expect(fixture.nativeElement.querySelector('[cdkFocusInitial]').textContent).toContain('Cancel');
    fixture.destroy();
  });
});
