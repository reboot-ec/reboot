import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, HashRouter, Link, Navigate, Route, Routes } from 'react-router-dom';
import { detectClientType } from '@reboot/api-client';
import { AuthLayout } from './components/templates/AuthLayout';
import { DashboardLayout } from './components/templates/DashboardLayout';
import { ProtectedRoute } from './components/templates/ProtectedRoute';
import { AuthProvider } from './context/AuthContext';
import { LoginPage } from './pages/LoginPage';
import { LandingPage } from './pages/LandingPage';
import { IdentityPage } from './pages/IdentityPage';
import { identityOidcConfigured } from './context/identityOidc';
import { RegisterPage } from './pages/RegisterPage';
import { organizationRoutes } from './pages/OidcOrganizationArea';
import { CitizenDashboardPage } from './pages/CitizenDashboardPage';
import { publicPublicationRoutes } from './pages/publications/Catalog';
import { RepairsPage } from './pages/repairs/RepairsPage';
import { RepairCreatePage } from './pages/repairs/RepairCreatePage';
import { DonationsPage } from './pages/donations/DonationsPage';
import { DonationCreatePage } from './pages/donations/DonationCreatePage';
import { RecyclingPage } from './pages/recycling/RecyclingPage';
import { RecyclingCreatePage } from './pages/recycling/RecyclingCreatePage';
import './styles/global.css';

const isWebClient = detectClientType() === 'WEB';
const useHashRouting = import.meta.env.MODE === 's3' ||
  window.location.protocol === 'file:' || !isWebClient;
const Router = useHashRouting ? HashRouter : BrowserRouter;

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <Router>
      {identityOidcConfigured ? <IdentityPage /> :
      <AuthProvider>
        <Routes>
          <Route path="/" element={isWebClient ? <LandingPage /> : <Navigate replace to="/organizations" />} />
          <Route element={<AuthLayout />}>
            <Route path="/login" element={<LoginPage />} />
            <Route path="/register" element={<RegisterPage />} />
          </Route>
          <Route element={<DashboardLayout />}>
            {publicPublicationRoutes}
            <Route element={<ProtectedRoute />}>
              <Route path="/dashboard" element={<CitizenDashboardPage />} />
              <Route path="/repairs" element={<RepairsPage />} />
              <Route path="/repairs/new" element={<RepairCreatePage />} />
              <Route path="/donations" element={<DonationsPage />} />
              <Route path="/donations/new" element={<DonationCreatePage />} />
              <Route path="/recycling" element={<RecyclingPage />} />
              <Route path="/recycling/new" element={<RecyclingCreatePage />} />
              {organizationRoutes}
            </Route>
          </Route>
          <Route path="*" element={<main className="container dashboard"><h1>Page not found</h1><Link to="/">Back to home</Link></main>} />
        </Routes>
      </AuthProvider>
      }
    </Router>
  </StrictMode>,
);
