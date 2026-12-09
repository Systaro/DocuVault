import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable } from 'rxjs';

/** The user's link between their Slack account and their account here. */
export interface SlackConnection {
  available: boolean;
  connected: boolean;
  slackName: string | null;
}

@Injectable({ providedIn: 'root' })
export class SlackConnectionService {
  private http = inject(HttpClient);

  /** A full-page navigation target: it sends the browser on to Sign in with Slack. */
  readonly connectUrl = '/api/integrations/slack/connect';

  get(): Observable<SlackConnection> {
    return this.http.get<SlackConnection>('/api/integrations/slack/connection');
  }

  disconnect(): Observable<void> {
    return this.http.delete<void>('/api/integrations/slack/connection');
  }
}
