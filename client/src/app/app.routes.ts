import { ActivatedRouteSnapshot, BaseRouteReuseStrategy, Routes } from '@angular/router';

export class ReportRouteReuseStrategy extends BaseRouteReuseStrategy {
  override shouldReuseRoute(future: ActivatedRouteSnapshot, current: ActivatedRouteSnapshot) {
    // Report state belongs to one analysis ID, including edits and selections.
    return super.shouldReuseRoute(future, current) && future.paramMap.get('id') === current.paramMap.get('id');
  }
}

export const routes: Routes = [
  { path: '', loadComponent: () => import('./features/upload/upload-screen').then(m => m.UploadScreen) },
  { path: 'reports/:id', loadComponent: () => import('./features/report/report-screen').then(m => m.ReportScreen) },
  { path: '**', redirectTo: '' },
];
