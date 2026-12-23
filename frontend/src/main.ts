import { inject, provideBrowserGlobalErrorListeners } from '@angular/core';
import { bootstrapApplication } from '@angular/platform-browser';
import { ActivatedRouteSnapshot, Router, provideRouter, withComponentInputBinding, withViewTransitions } from '@angular/router';
import { App } from './app/app';
import { lastFilters } from './app/filters';
import { keepFresh } from './app/fresh';
import { Holdings } from './app/holdings/holdings';
import { Activity } from './app/pages/activity';
import { Calendar } from './app/pages/calendar';
import { Health } from './app/pages/health';
import { Jobs } from './app/pages/jobs';
import { Profile } from './app/pages/profile';
import { Reports } from './app/pages/reports';
import { Research } from './app/pages/research';
import { Session } from './app/pages/session';
import { Settings } from './app/pages/settings';
import { Transactions } from './app/pages/transactions';
import { Report } from './app/pages/report';

function deepest(route: ActivatedRouteSnapshot): unknown { return route.firstChild ? deepest(route.firstChild) : route.routeConfig; }

bootstrapApplication(App, {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(
      [
        { path: 'holdings', component: Holdings, title: 'Holdings' },
        // The earlier address of one instrument, and the server's ?isin=.
        { path: 'holdings/:isin', redirectTo: ({ params }) => inject(Router).createUrlTree(['/holdings'], { queryParams: { stock: params['isin'] } }) },
        { path: 'reports', component: Reports, title: 'Reports' },
        { path: 'reports/:page', component: Report, title: 'Report' },
        { path: 'research/:kind', component: Research, title: 'Brief' },
        { path: 'research/:kind/:day', component: Report, title: 'Brief' },
        { path: 'transactions', component: Transactions, title: 'Transactions', canActivate: [lastFilters('transactions', ['kind', 'flow', 'from', 'to'])] },
        { path: 'calendar', component: Calendar, title: 'Calendar' },
        { path: 'settings', component: Settings, title: 'Settings' },
        { path: 'session', component: Session, title: 'Session' },
        { path: 'profile', component: Profile, title: 'Profile' },
        { path: 'health', component: Health, title: 'Health' },
        { path: 'jobs', component: Jobs, title: 'Jobs' },
        { path: 'activity', component: Activity, title: 'Activity', canActivate: [lastFilters('activity', ['filter'])] },
        { path: '**', redirectTo: 'holdings' },
      ],
      withComponentInputBinding(),
      // A filter or a page number is the same page: no fade over it.
      withViewTransitions({ skipInitialTransition: true, onViewTransitionCreated: ({ transition, from, to }) => {
        if (deepest(from) === deepest(to)) { transition.skipTransition(); }
      } }),
    ),
  ],
}).then((app) => keepFresh(app.injector.get(Router))).catch((err) => console.error(err));
