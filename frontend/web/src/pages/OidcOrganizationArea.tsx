import { useCallback, useState } from 'react';
import type { ReactNode } from 'react';
import { Navigate, Outlet, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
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
import { getProfileType } from '../context/profileIntent';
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

function ScopeGuard() {
  const { pathname } = useLocation();
  const { profileType, organizationPending, organizationError, refreshOrganization } = useAuth();
  if (!profileType) return <AccountDestination />;
  if (organizationPending) return <Spinner />;
  if (organizationError) return <><ErrorBanner error={organizationError} /><Button onClick={refreshOrganization}>Retry</Button></>;
  const organizationalRoute = /^\/organizations\//i.test(pathname);
  if (organizationalRoute !== (profileType === 'ORG_REPRESENTATIVE')) {
    return <Navigate replace to={profileType === 'CITIZEN' ? '/dashboard' : '/organizations/mine'} />;
  }
  return <Outlet />;
}

export const organizationRoutes = <>
  <Route element={<ScopeGuard />}>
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
  </Route>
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
  const [selectionError, setSelectionError] = useState<unknown>();
  const [selecting, setSelecting] = useState(false);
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
  const profileType = getProfileType(account);
  const eligible = account.status === 'ACTIVE' && account.authProvider === 'OIDC' &&
    account.classificationStatus === 'PENDING' && account.accountCategory === null && account.firstSelectionEligible === true;
  async function choose(intent: ProfileIntent) {
    if (!eligible || selecting) return;
    setSelecting(true);
    setSelectionError(undefined);
    try {
      const current = await getAccount();
      const selected = await oidcRequest<Profile>(current, '/api/v1/me/account-category', {
        method: 'POST', json: { accountCategory: intent === 'citizen' ? 'INDIVIDUAL' : 'ORGANIZATIONAL' },
      });
      if (selected?.data.id !== account.id) throw new Error('Account verification failed.');
      profile.reload();
      navigate('/login', { replace: true });
    } catch (failure) {
      setSelectionError(failure);
    } finally {
      setSelecting(false);
    }
  }
  return <AccountProvider session={{
    user: account,
    loading: false,
    sessionError: null,
    profileType,
    profilePath: '/profile',
    request,
    login: async () => { throw new Error('Sign in through Keycloak.'); },
    logout: signOut,
  }}>
    <Routes>
      <Route path="/login" element={<AccountDestination />} />
      <Route path="/choose-profile" element={eligible ? <>
        {selectionError != null && <><ErrorBanner error={selectionError} /><Button onClick={profile.reload}>Retry</Button></>}
        {selecting ? <Spinner /> : <AccountDestination choose={choose} />}
      </> : <AccountDestination />} />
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
  const { user, organizationPending, organizationError, organizationId, organizationStatus, profileType,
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
    if (user?.authProvider === 'OIDC' && user.status === 'ACTIVE' && user.classificationStatus === 'PENDING'
        && user.accountCategory === null && user.firstSelectionEligible === true) return <Navigate replace to="/choose-profile" />;
    return <p role="alert">Your account requires review. Contact support to verify your account type.</p>;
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
