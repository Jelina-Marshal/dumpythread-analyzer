import { provideHttpClient } from '@angular/common/http';
import { bootstrapApplication } from '@angular/platform-browser';
import { provideRouter, RouteReuseStrategy } from '@angular/router';

import { App } from './app/app';
import { ReportRouteReuseStrategy, routes } from './app/app.routes';

bootstrapApplication(App, {
  providers: [provideHttpClient(), provideRouter(routes), { provide: RouteReuseStrategy, useClass: ReportRouteReuseStrategy }],
}).catch(error => console.error(error));
