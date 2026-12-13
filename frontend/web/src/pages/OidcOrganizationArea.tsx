import { useCallback, useState } from 'react';
import type { ReactNode } from 'react';
import { Navigate, Route, Routes, useNavigate } from 'react-router-dom';
import type { User as Profile } from '@reboot/shared-types';
import type { UserManager } from 'oidc-client-ts';
import { Button } from '../components/atoms/Button';
import { Spinner } from '../components/atoms/Spinner';
import { ErrorBanner } from '../components/molecules/ErrorBanner';
import { DashboardLayout } from '../components/templates/DashboardLayout';
import { IdentityFrame, IdentityProgress } from '../components/templates/IdentityFrame';
import { AccountProvider, useAuth } from '../context/AuthContext';
import type { api } from '../context/api';
import { identityProfile, oidcRequest } from '../context/identityOidc';
import { getProfileIntent, saveProfileIntent } from '../context/profileIntent';
import type { ProfileIntent } from '../context/profileIntent';
import { useApiQuery } from '../hooks/useApiQuery';
import { OrganizationsPage } from './OrganizationsPage';
import { OrganizationDetailPage } from './OrganizationDetailPage';
import { CreateOrganizationPage } from './CreateOrganizationPage';
import { MyOrganizationsPage } from './MyOrganizationsPage';
import { OrganizationDashboardPage } from './OrganizationDashboardPage';
import { CitizenDashboardPage } from './CitizenDashboardPage';

import { DevicesPage } from './devices/DevicesPage';
import { MyPublications, publicPublicationRoutes } from './publications/Catalog';
import { Management } from './publications/Management';

export const organizationRoutes = <>
  <Route path="/publications/mine" element={<MyPublications />} />
  <Route path="/publications/new" element={<Management />} />
  {['/publications/mine', '/organizations/:organizationId/publications'].map(base =>
    <Route key={base} path={base + '/:id'}>
      <Route index element={<Management />} />
      <Route path="edit" element={<Management editing />} />
    </Route>)}
  <Route path="/organizations/:organizationId/publications/new" element={<Management />} />
  <Route path="/devices" element={<DevicesPage />} />
  <Route path="/organizations/:organizationId/devices" element={<DevicesPage />} />
  <Route path="/org-dashboard" element={<OrganizationDashboardPage />} />
  <Route path="/organizations" element={<OrganizationsPage />} />
  <Route path="/organizations/new" element={<CreateOrganizationPage />} />
  <Route path="/organizations/mine" element={<MyOrganizationsPage />} />
  <Route path="/organizations/:id" element={<OrganizationDetailPage />} />
</>;

export function OidcOrganizationArea({ manager, signOut, renderProfile }: {
  manager: UserManager;
  signOut: () => Promise<void>;
  renderProfile: (profile: Profile, onSaved: (profile: Profile) => void) => ReactNode;
}) {
  const navigate = useNavigate();
  const [chosenIntent, setChosenIntent] = useState<ProfileIntent | null>(null);
  const getAccount = useCallback(async () => {
    const current = await manager.getUser();
    if (!current || current.expired) throw new Error('Sign in again to continue.');
    return current;
  }, [manager]);
  const loadProfile = useCallback(async (signal: AbortSignal) => identityProfile(await getAccount(), { signal }), [getAccount]);
  const profile = useApiQuery(loadProfile);
  const request = useCallback(async <T,>(...[path, options]: Parameters<typeof api.request>) =>
    oidcRequest<T>(await getAccount(), path, options), [getAccount]);

  if (profile.pending) return <IdentityProgress message="Preparing your workspace…" />;
  if (!profile.data) return <main className="container dashboard">
    <ErrorBanner error={profile.error} />
    <Button onClick={profile.reload}>Retry</Button>
    <Button onClick={() => void signOut()}>Sign out</Button>
  </main>;

  const account = profile.data;
  const intent = chosenIntent ?? getProfileIntent(account.id);
  return <AccountProvider discoverMembership session={{
    user: account,
    loading: false,
    sessionError: null,
    profileType: intent === 'representative' ? 'ORG_REPRESENTATIVE' : intent === 'citizen' ? 'CITIZEN' : null,
    profilePath: '/profile',
    request,
    login: async () => { throw new Error('Sign in through Keycloak.'); },
    logout: signOut,
  }}>
    <Routes>
      <Route path="/login" element={<AccountDestination />} />
      <Route path="/choose-profile" element={<AccountDestination choose={intent => {
        saveProfileIntent(account.id, intent);
        setChosenIntent(intent);
        navigate('/login', { replace: true });
      }} />} />
      <Route path="/profile" element={renderProfile(account, next => profile.updateData(() => next))} />
      <Route element={<DashboardLayout />}>
        <Route path="/dashboard" element={<IndividualDashboard />} />
        {publicPublicationRoutes}
        {organizationRoutes}
      </Route>
      <Route path="*" element={<Navigate replace to="/login" />} />
    </Routes>
  </AccountProvider>;
}

function IndividualDashboard() {
  const { organizationPending, organizationError, profileType } = useAuth();
  if (organizationPending) return <Spinner />;
  if (organizationError || profileType !== 'CITIZEN') return <AccountDestination />;
  return <CitizenDashboardPage />;
}

function AccountDestination({ choose }: { choose?: (intent: ProfileIntent) => void }) {
  const { organizationPending, organizationError, organizationId, organizationStatus, profileType,
    refreshOrganization } = useAuth();

  if (organizationPending) return <IdentityProgress message="Preparing your workspace…" />;
  if (organizationError) return <IdentityFrame><section className="card auth-card">
    <ErrorBanner error={organizationError} />
    <Button onClick={refreshOrganization}>Retry</Button>
  </section></IdentityFrame>;
  if (organizationId) return <Navigate replace to={organizationStatus === 'ACTIVE'
    ? '/org-dashboard' : `/organizations/${organizationId}`} />;
  if (!choose) {
    if (profileType === 'ORG_REPRESENTATIVE') return <Navigate replace to="/organizations/new" />;
    if (profileType === 'CITIZEN') return <Navigate replace to="/dashboard" />;
    return <Navigate replace to="/choose-profile" />;
  }

  return <IdentityFrame><section className="card auth-card">
    <h1>How will you use REBOOT?</h1>
    <p>Choose where to start. Your organization permissions depend on your membership.</p>
    <div className="field">
      <Button onClick={() => choose('citizen')}>Continue as an individual</Button>
      <Button onClick={() => choose('representative')}>Represent an organization</Button>
    </div>
  </section></IdentityFrame>;
}
