import {Injectable} from '@angular/core';
import {HttpClient} from "@angular/common/http";
import {Observable} from 'rxjs';


@Injectable({
  providedIn: 'root'
})
export class WorkoutClient {

  constructor(private httpClient: HttpClient) {
  }

  copyCalendarToCalendar(startDate, endDate, types, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, platformDirection, expectedActions = null, expectedUnidentifiedActivityDates = null, copyOnceMoveNotes = false, allowCopyOnceSourceWrite = false, selectedAddActions = null): Observable<any> {
    return this.httpClient
      .post(`/api/workout/copy-calendar-to-calendar`, {startDate, endDate, types, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, expectedActions, expectedUnidentifiedActivityDates, copyOnceMoveNotes, allowCopyOnceSourceWrite, selectedAddActions, ...platformDirection})
  }

  previewCalendarToCalendar(startDate, endDate, types, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, platformDirection, copyOnceMoveNotes = false): Observable<any> {
    return this.httpClient
      .post(`/api/workout/copy-calendar-to-calendar/preview`, {startDate, endDate, types, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, copyOnceMoveNotes, ...platformDirection})
  }

  calendarFeedToday(targetPlatform: string): Observable<string> {
    return this.httpClient.get<string>(`/api/workout/copy-calendar-to-calendar/calendar-feed/today`, {
      params: {targetPlatform},
    })
  }

  copyCalendarToLibrary(name, startDate, endDate, types, platformDirection, isPlan): Observable<any> {
    return this.httpClient
      .post(`/api/workout/copy-calendar-to-library`, {name, startDate, endDate, types, ...platformDirection, isPlan})
  }

  copyLibraryToLibrary(externalData, targetLibraryContainer, platformDirection): Observable<any> {
    return this.httpClient
      .post(`/api/workout/copy-library-to-library`, {
        workoutExternalData: externalData,
        targetLibraryContainer, ...platformDirection
      })
  }

  findWorkoutsByName(platform, name): Observable<any> {
    return this.httpClient.get(`/api/workout/find`, {params: {platform, name}})
  }

  previewScheduledCopyOnce(types, skipSynced, defaultStartTime, platformDirection, intervalMinutes: number): Observable<{preview: Record<string, unknown>, timezone: string, token: string}> {
    return this.httpClient.post<{preview: Record<string, unknown>, timezone: string, token: string}>(`/api/workout/copy-calendar-to-calendar/schedule/preview`, {
      types, skipSynced, defaultStartTime, trainerRoadSyncMode: 'COPY_ONCE', intervalMinutes, ...platformDirection
    })
  }

  scheduleCopyCalendarToCalendar(startDate, endDate, types, skipSynced, defaultStartTime, trainerRoadSyncMode, allowStaleRemoval, platformDirection, intervalMinutes: number, copyOncePreviewToken: string | null = null): Observable<any> {
    return this.httpClient
      .post(`/api/workout/copy-calendar-to-calendar/schedule`, {
        startDate,
        endDate,
        types,
        skipSynced,
        defaultStartTime,
        trainerRoadSyncMode,
        allowStaleRemoval,
        intervalMinutes,
        copyOncePreviewToken,
        mirrorByTrainerRoadId: trainerRoadSyncMode === 'MIRROR' && allowStaleRemoval,
        allowUnidentifiedSourceRemoval: trainerRoadSyncMode === 'MIRROR' && allowStaleRemoval,
        ...platformDirection
      })
  }

  getScheduleRequests(): Observable<any> {
    return this.httpClient.get(`/api/workout/copy-calendar-to-calendar/schedule`)
  }

  deleteScheduleRequest(id: any) {
    return this.httpClient.delete(`/api/workout/copy-calendar-to-calendar/schedule/${id}`)
  }
}
