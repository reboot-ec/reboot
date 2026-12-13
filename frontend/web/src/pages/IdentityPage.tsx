import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, Routes, useLocation, useNavigate } from 'react-router-dom';
import { publicPublicationRoutes } from './publications/Catalog';
import type { User as Profile } from '@reboot/shared-types';
import type { User } from 'oidc-client-ts';
import { ErrorResponse } from 'oidc-client-ts';
import { Button } from '../components/atoms/Button';
import { ErrorBanner } from '../components/molecules/ErrorBanner';
import { FormField } from '../components/molecules/FormField';
import { IdentityFrame, IdentityProgress } from '../components/templates/IdentityFrame';
import { createIdentitySession, identityProfile } from '../context/identityOidc';
import { useAuth } from '../context/AuthContext';
import { NativeBrowserError } from '../context/nativeIdentity';
import { LandingPage } from './LandingPage';
import { OidcOrganizationArea } from './OidcOrganizationArea';

type IdentitySession = ReturnType<typeof createIdentitySession>;

function GuestCatalog() {
  return <main className="container dashboard">
    <Link className="brand" to="/">REBOOT</Link>
    <Routes>{publicPublicationRoutes}</Routes>
  </main>;
}

function isCatalog(path: string) {
  return /^\/publications(?:\/[a-f0-9-]{36})?\/?$/i.test(path);
}

export function IdentityPage() {
  const { pathname } = useLocation();
  const [session] = useState(() => {
    try {
      return createIdentitySession();
    } catch {
      return null;
    }
  });

  if (session) return <IdentityAccount session={session} />;
  if (pathname === '/') return <LandingPage />;
  if (isCatalog(pathname)) return <GuestCatalog />;
  return <IdentityFrame>
    <section className="card auth-card">
      <h1>Sign-in unavailable</h1>
      <p role="alert">Identity requires a configured Keycloak client and an HTTPS or localhost address.</p>
    </section>
  </IdentityFrame>;
}

function IdentityAccount({ session }: { session: IdentitySession }) {
  const { pathname } = useLocation();
  const navigate = useNavigate();
  const callbackNavigation = useRef(navigate);
  const [returnPath] = useState(session.returnPath);
  const [user, setUser] = useState<User | null>(null);
  const [starting, setStarting] = useState(true);
  const [redirecting, setRedirecting] = useState(false);
  const [signingOut, setSigningOut] = useState(false);
  const signOutPending = useRef(false);
  const [sessionError, setSessionError] = useState<string>();

  useEffect(() => {
    callbackNavigation.current = navigate;
  }, [navigate]);

  useEffect(() => {
    const { manager } = session;
    let active = true;
    const unsubscribe = manager.events.addUserLoaded(setUser);
    const unloaded = manager.events.addUserUnloaded(() => {
      if (!signOutPending.current) setUser(null);
    });
    const expired = manager.events.addAccessTokenExpired(() => {
      if (signOutPending.current) return;
      setUser(null);
      setSessionError('Your session expired. Sign in again to continue.');
      void manager.removeUser();
    });

    session.start().then(current => {
      if (!active) return;
      setUser(current);
      if (current?.refresh_token) manager.startSilentRenew();
    }).catch(() => {
      if (active) setSessionError('Keycloak could not complete sign-in. Try again.');
    }).finally(() => {
      if (active) {
        setStarting(false);
        if (returnPath) callbackNavigation.current(returnPath, { replace: true });
      }
    });

    return () => {
      active = false;
      unsubscribe();
      unloaded();
      expired();
      manager.stopSilentRenew();
    };
  }, [returnPath, session]);

  async function changeSession(action: () => Promise<void>, message: string) {
    setRedirecting(true);
    setSessionError(undefined);
    try {
      await action();
    } catch (error) {
      if (error instanceof NativeBrowserError) {
        setSessionError(error.message);
      } else if (error instanceof ErrorResponse && error.error === 'invalid_origin') {
        setSessionError('Keycloak rejected this app origin. Check Web Origins on the Keycloak client.');
      } else if (error instanceof ErrorResponse && error.error === 'invalid_grant') {
        setSessionError('Keycloak rejected the authorization code. Start a new sign-in from REBOOT.');
      } else if (session.isNative && error instanceof TypeError) {
        setSessionError('REBOOT could not reach Keycloak. Check the network and the allowed app origin.');
      } else {
        setSessionError(message);
      }
    } finally {
      setRedirecting(false);
    }
  }

  async function signOut() {
    if (!user || signOutPending.current) return;
    signOutPending.current = true;
    setSigningOut(true);
    setSessionError(undefined);
    try {
      await session.signOut(user);
      if (session.isNative) navigate('/', { replace: true });
    } catch {
      setSessionError('Keycloak could not confirm sign-out. Sign in again to continue.');
    } finally {
      setUser(null);
      signOutPending.current = false;
      setSigningOut(false);
    }
  }

  if (pathname === '/' && (!starting || !returnPath)) return <LandingPage />;
  if (starting) return <IdentityProgress message={returnPath === '/' ? 'Finishing sign-out…' : 'Preparing your workspace…'} />;

  if (!user) {
    if (isCatalog(pathname)) return <GuestCatalog />;
    return <IdentityFrame><section className="card auth-card identity-access-card">
      <h1>Sign in to REBOOT</h1>
      <p>Access your profile and organizations with your REBOOT account.</p>
      {sessionError && <p role="alert">{sessionError}</p>}
      <div className="identity-actions" aria-busy={redirecting}>
        <Button disabled={redirecting} onClick={() => void changeSession(
          session.signIn, 'Could not open Keycloak. Try again.'
        )}>Sign in with Keycloak</Button>
        <Button className="quiet-button" disabled={redirecting} onClick={() => void changeSession(
          session.register, 'Could not open registration. Try again.'
        )}>Create account</Button>
      </div>
      <p className="identity-action-status" role="status">{redirecting ? 'Continue in Keycloak…' : ''}</p>
    </section></IdentityFrame>;
  }

  return <>
  <div {...{ inert: signingOut ? '' : undefined }}>
  <OidcOrganizationArea key={user.profile.sub} manager={session.manager} signOut={signOut}
    renderProfile={(profile, onSaved) => <IdentityFrame><section className="card auth-card">
    <div className="card-header">
      <h1>My profile</h1>
      <Button className="quiet-button" disabled={signingOut} onClick={() => void signOut()}>Sign out</Button>
    </div>
    {sessionError && <p role="alert">{sessionError}</p>}
    <IdentityProfile user={user} profile={profile} onSaved={onSaved} />
  </section></IdentityFrame>} />
  </div>
  {signingOut && <div className="session-overlay"><p className="spinner" role="status">Signing out…</p></div>}
  </>;
}

function IdentityProfile({ user, profile, onSaved }: {
  user: User;
  profile: Profile;
  onSaved: (profile: Profile) => void;
}) {
  const { profileType, organizationId, organizationPending, organizationError } = useAuth();
  const [error, setError] = useState<unknown>();
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fullName = String(new FormData(event.currentTarget).get('fullName')).trim();
    if (!fullName) return;
    setSaving(true);
    setSaved(false);
    setError(undefined);
    try {
      onSaved(await identityProfile(user, { fullName }));
      setSaved(true);
    } catch (error) {
      setError(error);
    } finally {
      setSaving(false);
    }
  }

  return <>
    <dl className="identity-profile">
      <div><dt>Email</dt><dd>{profile.email}</dd></div>
      <div><dt>REBOOT ID</dt><dd>{profile.id}</dd></div>
      {!organizationPending && !organizationError && profileType && (
        <div><dt>Account type</dt><dd>{profileType === 'CITIZEN' ? 'Individual' : 'Organization representative'}</dd></div>
      )}
      {profile.roles.length > 0 && <div><dt>System roles</dt><dd>{profile.roles.join(', ')}</dd></div>}
    </dl>
    <ErrorBanner error={error} />
    <form onSubmit={save}>
      <fieldset disabled={saving}>
        <FormField key={profile.fullName} label="Full name" name="fullName"
          autoComplete="name" defaultValue={profile.fullName} maxLength={255} required />
        <Button type="submit">{saving ? 'Saving…' : 'Save profile'}</Button>
      </fieldset>
    </form>
    {saved && <p role="status">Profile saved.</p>}
    <footer className="actions">
      <Link to="/login">Go to my dashboard</Link>
      {!organizationId && !organizationPending && !organizationError && <Link to="/choose-profile">Choose how to use REBOOT</Link>}
    </footer>
  </>;
}
