import { Routes } from '@angular/router';

export const routes: Routes = [
  { path: '', loadComponent: () => import('./features/upload/upload-screen').then(m => m.UploadScreen) },
  { path: 'reports/:id', loadComponent: () => import('./features/report/report-screen').then(m => m.ReportScreen) },
  { path: '**', redirectTo: '' },
];
