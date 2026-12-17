import { CssBaseline, ThemeProvider, createTheme } from '@mui/material';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { BrowserRouter, Route, Routes } from 'react-router';
import { LoginPage } from '../features/auth/LoginPage';
import { MfaEnrolPage } from '../features/auth/MfaEnrolPage';
import { MfaVerifyPage } from '../features/auth/MfaVerifyPage';
import { PasswordChangePage } from '../features/auth/PasswordChangePage';
import { ForgotPasswordPage, ResetPasswordPage } from '../features/auth/PasswordResetPages';
import { RequireSession } from '../features/auth/session';
import { SetupPage } from '../features/auth/SetupPage';
import { HomePage } from '../features/home/HomePage';
import { SecuritySettingsPage } from '../features/admin/SecuritySettingsPage';
import { UserDetailPage } from '../features/admin/UserDetailPage';
import { UsersPage } from '../features/admin/UsersPage';
import { RequireAdmin } from '../features/auth/session';
import { ProjectsPage } from '../features/projects/ProjectsPage';
import { ProjectWorkspace } from '../features/projects/ProjectWorkspace';
import { GovernancePage } from '../features/admin/GovernancePage';
import { AiPage } from '../features/admin/AiPage';
import { ExecutionPage } from '../features/admin/ExecutionPage';
import { DocumentTemplatesPage } from '../features/admin/DocumentTemplatesPage';
import { AuditPage } from '../features/admin/AuditPage';
import { IntegrationsPage } from '../features/admin/IntegrationsPage';
import { SettingsPage } from '../features/admin/SettingsPage';
import { AboutPage } from '../features/about/AboutPage';
import { AdminDashboardPage } from '../features/dashboard/AdminDashboardPage';
import { NotificationsPage } from '../features/notifications/NotificationsPage';
import { AppShell } from './AppShell';

/**
 * Information and warning colours are darker than the library defaults so white chip text meets the
 * WCAG AA contrast ratio of 4.5:1 (found by the axe-core check in the M17 browser smoke, D-193).
 */
// Helper text under a disabled field often says why it is disabled (NFR-USE-02), so it keeps the
// secondary text colour (about 7:1) instead of MUI's disabled colour, which fails WCAG contrast.
const theme = createTheme({
  palette: { mode: 'light', info: { main: '#01579b' }, warning: { main: '#a84f00' } },
  components: { MuiFormHelperText: { styleOverrides: { root: { '&.Mui-disabled': { color: 'rgba(0, 0, 0, 0.6)' } } } } },
});

export function createQueryClient() {
  return new QueryClient({ defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } } });
}

export function AppRoutes() {
  return (
    <AppShell>
      <Routes>
        <Route path="/setup" element={<SetupPage />} />
        <Route path="/login" element={<LoginPage />} />
        <Route path="/password/forgot" element={<ForgotPasswordPage />} />
        <Route path="/password/reset" element={<ResetPasswordPage />} />
        <Route path="/mfa/verify" element={<RequireSession allow={['MFA_PENDING']}><MfaVerifyPage /></RequireSession>} />
        <Route
          path="/mfa/enrol"
          element={<RequireSession allow={['MFA_ENROLMENT_REQUIRED', 'FULL']}><MfaEnrolPage /></RequireSession>}
        />
        <Route
          path="/password/change"
          element={<RequireSession allow={['PASSWORD_CHANGE_REQUIRED', 'FULL']}><PasswordChangePage /></RequireSession>}
        />
        <Route path="/notifications" element={<RequireSession><NotificationsPage /></RequireSession>} />
        <Route path="/admin" element={<RequireSession><RequireAdmin><AdminDashboardPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/audit" element={<RequireSession><RequireAdmin><AuditPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/users" element={<RequireSession><RequireAdmin><UsersPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/users/:id" element={<RequireSession><RequireAdmin><UserDetailPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/security" element={<RequireSession><RequireAdmin><SecuritySettingsPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/execution" element={<RequireSession><RequireAdmin><ExecutionPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/document-templates" element={<RequireSession><RequireAdmin><DocumentTemplatesPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/ai" element={<RequireSession><RequireAdmin><AiPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/governance" element={<RequireSession><RequireAdmin><GovernancePage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/settings" element={<RequireSession><RequireAdmin><SettingsPage /></RequireAdmin></RequireSession>} />
        <Route path="/admin/integrations" element={<RequireSession><RequireAdmin><IntegrationsPage /></RequireAdmin></RequireSession>} />
        <Route path="/about" element={<AboutPage />} />
        <Route path="/projects" element={<RequireSession><ProjectsPage /></RequireSession>} />
        <Route path="/projects/:id" element={<RequireSession><ProjectWorkspace /></RequireSession>} />
        <Route path="/projects/:id/:section" element={<RequireSession><ProjectWorkspace /></RequireSession>} />
        <Route path="*" element={<RequireSession><HomePage /></RequireSession>} />
      </Routes>
    </AppShell>
  );
}

export function App({ queryClient = createQueryClient() }: { queryClient?: QueryClient }) {
  return (
    <ThemeProvider theme={theme}>
      <CssBaseline />
      <QueryClientProvider client={queryClient}>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </QueryClientProvider>
    </ThemeProvider>
  );
}
