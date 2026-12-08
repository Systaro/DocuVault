import { Component, computed, inject, input, signal } from '@angular/core';
import { takeUntilDestroyed, toObservable } from '@angular/core/rxjs-interop';
import { RouterLink, RouterLinkActive } from '@angular/router';
import { Observable, catchError, map, of, startWith, switchMap } from 'rxjs';
import { Space, SpacesService } from '../../core/api/spaces.service';
import { InboxService } from '../../core/api/inbox.service';
import { AnnotationsService } from '../../core/api/annotations.service';
import { CapabilitiesService } from '../../core/capabilities/capabilities.service';
import { SpaceRoutePipe } from '../pipes/space-route.pipe';

/**
 * The head of a space's sidebar: which space this is (logo, group, name) and one
 * row of icon tabs to its pages. The space itself and Ask about a space both show
 * it, so asking never loses the way back.
 *
 * The host's own actions (share, members) are projected to the right of the name;
 * content marked `contextStart` goes before the logo.
 */
@Component({
  selector: 'app-space-context',
  standalone: true,
  imports: [RouterLink, RouterLinkActive, SpaceRoutePipe],
  template: `
    <div class="context-header">
      <ng-content select="[contextStart]"></ng-content>
      @if (logo(); as logo) {
        <img class="context-logo" [src]="logo" [alt]="space().name" />
      } @else {
        <span translate="no" class="material-icons context-icon">folder_special</span>
      }
      <div class="context-text">
        @if (groupPath(); as gPath) {
          <a class="context-group" [routerLink]="gPath | spaceRoute" [title]="groupLabel()">{{ groupLabel() }}</a>
        }
        <span class="context-name" [title]="space().name">{{ space().name }}</span>
      </div>
      <ng-content></ng-content>
    </div>

    <!-- One row of icons; the label lives in the tooltip. -->
    <nav class="context-nav" aria-label="Space">
      <a
        [routerLink]="space().fullPath | spaceRoute"
        [routerLinkActiveOptions]="{ exact: true }"
        routerLinkActive="active"
        class="nav-item"
        title="Overview"
        aria-label="Overview"
      >
        <span translate="no" class="material-icons">home</span>
      </a>
      @if (caps.aiChat()) {
        <a
          routerLink="/ask"
          [queryParams]="{ space: space().id }"
          class="nav-item"
          [class.active]="askActive()"
          [attr.aria-current]="askActive() ? 'page' : null"
          title="Ask AI about this space"
          aria-label="Ask"
        >
          <span translate="no" class="material-icons">auto_awesome</span>
        </a>
      }
      <a
        [routerLink]="space().fullPath | spaceRoute:'tasks'"
        routerLinkActive="active"
        class="nav-item"
        title="Tasks"
        aria-label="Tasks"
      >
        <span translate="no" class="material-icons">task_alt</span>
      </a>
      @if (caps.aiInbox()) {
        <a
          [routerLink]="space().fullPath | spaceRoute:'inbox'"
          routerLinkActive="active"
          class="nav-item"
          [title]="unsortedCount() > 0 ? 'Inbox (' + unsortedCount() + ' unsorted)' : 'Inbox'"
          [attr.aria-label]="unsortedCount() > 0 ? 'Inbox, ' + unsortedCount() + ' unsorted' : 'Inbox'"
        >
          <span translate="no" class="material-icons">move_to_inbox</span>
          @if (unsortedCount() > 0) {
            <span class="inbox-badge" aria-hidden="true">{{ unsortedCount() > 99 ? '99+' : unsortedCount() }}</span>
          }
        </a>
      }
      @if (canManage()) {
        <a
          [routerLink]="space().fullPath | spaceRoute:'settings'"
          routerLinkActive="active"
          class="nav-item"
          title="Space settings"
          aria-label="Settings"
        >
          <span translate="no" class="material-icons">settings</span>
        </a>
      }
    </nav>
  `,
  styles: [`
    :host {
      display: block;
      flex-shrink: 0;
    }

    .context-header {
      display: flex;
      align-items: center;
      gap: var(--spacing-sm);
      padding: var(--spacing-md);
      font-size: 13px;
      font-weight: 600;
      color: var(--text-secondary);
      text-transform: uppercase;
      letter-spacing: 0.5px;
      border-bottom: 1px solid var(--border);
    }

    .context-icon {
      font-size: 18px;
      color: var(--primary);
    }

    .context-logo {
      width: 24px;
      height: 24px;
      border-radius: var(--radius-sm);
      object-fit: contain;
      flex-shrink: 0;
    }

    .context-text {
      flex: 1;
      min-width: 0;
      display: flex;
      flex-direction: column;
      line-height: 1.25;
    }

    .context-group {
      font-size: 11px;
      font-weight: 500;
      color: var(--text-muted);
      text-decoration: none;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;

      &:hover {
        color: var(--primary);
        text-decoration: underline;
      }
    }

    .context-name {
      font-size: 13px;
      font-weight: 600;
      color: var(--text-primary);
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .context-nav {
      display: flex;
      align-items: center;
      gap: 2px;
      padding: 6px var(--spacing-sm);
      border-bottom: 1px solid var(--border);
    }

    .nav-item {
      position: relative;
      display: inline-flex;
      align-items: center;
      justify-content: center;
      flex-shrink: 0;
      width: 36px;
      height: 32px;
      color: var(--text-secondary);
      text-decoration: none;
      border-radius: var(--radius-md);
      transition: all var(--transition);

      .material-icons {
        font-size: 20px;
      }

      &:hover {
        color: var(--text-primary);
        background: var(--background);
      }

      &.active {
        color: var(--primary);
        background: color-mix(in srgb, var(--primary) 10%, transparent);
      }

      &:focus-visible {
        outline: 2px solid var(--primary);
        outline-offset: 1px;
      }
    }

    /* Sits on the icon's corner; the ring in the surface colour keeps it
       readable over the active and hover backgrounds. */
    .inbox-badge {
      position: absolute;
      top: -3px;
      right: -3px;
      min-width: 18px;
      height: 18px;
      padding: 0 4px;
      box-sizing: border-box;
      border: 2px solid var(--surface);
      border-radius: 999px;
      background: var(--primary);
      color: #fff;
      font-size: 10px;
      font-weight: 700;
      line-height: 14px;
      text-align: center;
    }
  `]
})
export class SpaceContextComponent {
  space = input.required<Space>();
  /** Ask lives outside the space's routes, so the page says when it is the one showing. */
  askActive = input(false);

  protected readonly caps = inject(CapabilitiesService);
  private readonly spaces = inject(SpacesService);
  private readonly inbox = inject(InboxService);
  private readonly annotations = inject(AnnotationsService);

  unsortedCount = signal(0);
  /** ADMIN on this space (or super admin) shows the Settings tab; the backend enforces the same rule. */
  canManage = signal(false);
  /** Logo inherited from the nearest ancestor group when the space has none of its own. */
  private readonly parentLogoUrl = signal<string | null>(null);

  logo = computed(() => this.space().logoUrl || this.parentLogoUrl());
  /** Full path of the parent group (everything before the last segment), or null for top-level spaces. */
  groupPath = computed(() => {
    const space = this.space();
    if (!space.parentId) return null;
    const idx = space.fullPath.lastIndexOf('/');
    return idx > 0 ? space.fullPath.slice(0, idx) : null;
  });
  groupLabel = computed(() => this.groupPath()?.split('/').join(' / ') ?? '');

  constructor() {
    const spaceId$ = toObservable(computed(() => this.space().id));

    spaceId$.pipe(
      switchMap(id => this.inbox.getUnsortedCount(id).pipe(
        map(res => res.count),
        catchError(() => of(0)),
        startWith(0)
      )),
      takeUntilDestroyed()
    ).subscribe(count => this.unsortedCount.set(count));

    spaceId$.pipe(
      switchMap(id => this.annotations.getMyPermission(id).pipe(
        map(res => res.level === 'ADMIN'),
        catchError(() => of(false)),
        startWith(false)
      )),
      takeUntilDestroyed()
    ).subscribe(admin => this.canManage.set(admin));

    toObservable(this.space).pipe(
      switchMap(space => this.inheritedLogo(space).pipe(startWith(null))),
      takeUntilDestroyed()
    ).subscribe(url => this.parentLogoUrl.set(url));
  }

  /** Walks up the group chain until a logo is found (spaces don't carry their parent's logoUrl). */
  private inheritedLogo(space: Space): Observable<string | null> {
    if (space.logoUrl || !space.parentId) return of(null);
    return this.spaces.getSpace(space.parentId).pipe(
      switchMap(parent => parent.logoUrl ? of(parent.logoUrl) : this.inheritedLogo(parent)),
      catchError(() => of(null))
    );
  }
}
