import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import type { User as Profile } from '@reboot/shared-types';
import type { User } from 'oidc-client-ts';
import { ErrorResponse } from 'oidc-client-ts';
import { Button } from '../components/atoms/Button';
import { Spinner } from '../components/atoms/Spinner';
import { ErrorBanner } from '../components/molecules/ErrorBanner';
import { FormField } from '../components/molecules/FormField';
import { IdentityFrame } from '../components/templates/IdentityFrame';
import { createIdentitySession, identityProfile } from '../context/identityOidc';
import { NativeBrowserError } from '../context/nativeIdentity';
import { LandingPage } from './LandingPage';

type IdentitySession = ReturnType<typeof createIdentitySession>;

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
  const [sessionError, setSessionError] = useState<string>();

  useEffect(() => {
    callbackNavigation.current = navigate;
  }, [navigate]);

  useEffect(() => {
    const { manager } = session;
    let active = true;
    const unsubscribe = manager.events.addUserLoaded(setUser);
    const unloaded = manager.events.addUserUnloaded(() => setUser(null));
    const expired = manager.events.addAccessTokenExpired(() => {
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

  if (pathname === '/' && (!starting || !returnPath)) return <LandingPage />;
  if (starting) return <IdentityFrame><Spinner /></IdentityFrame>;

  if (!user) {
    return <IdentityFrame><section className="card auth-card">
      <h1>Sign in to REBOOT</h1>
      {sessionError && <p role="alert">{sessionError}</p>}
      <Button disabled={redirecting} onClick={() => void changeSession(
        session.signIn, 'Could not open Keycloak. Try again.'
      )}>{redirecting ? 'Opening Keycloak…' : 'Sign in with Keycloak'}</Button>
      <footer>
        <Button disabled={redirecting} onClick={() => void changeSession(
          session.register, 'Could not open registration. Try again.'
        )}>Create account</Button>
      </footer>
    </section></IdentityFrame>;
  }

  return <IdentityFrame><section className="card auth-card">
    <div className="card-header">
      <h1>My profile</h1>
      <Button disabled={redirecting} onClick={() => void changeSession(
        async () => {
          await session.signOut(user);
          if (session.isNative) navigate('/', { replace: true });
        }, 'Keycloak could not confirm sign-out. Close the browser if using a shared device.'
      )}>Sign out</Button>
    </div>
    {sessionError && <p role="alert">{sessionError}</p>}
    <IdentityProfile user={user} />
  </section></IdentityFrame>;
}

function IdentityProfile({ user }: { user: User }) {
  const currentUser = useRef(user);
  const subject = user.profile.sub;
  const [profile, setProfile] = useState<Profile>();
  const [error, setError] = useState<unknown>();
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    currentUser.current = user;
  }, [user]);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setError(undefined);
    identityProfile(currentUser.current, { signal: controller.signal }).then(profile => {
      if (!controller.signal.aborted) setProfile(profile);
    }).catch(error => {
      if (!controller.signal.aborted) {
        setProfile(undefined);
        setError(error);
      }
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [subject, attempt]);

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const fullName = String(new FormData(event.currentTarget).get('fullName')).trim();
    if (!fullName) return;
    setSaving(true);
    setSaved(false);
    setError(undefined);
    try {
      setProfile(await identityProfile(user, { fullName }));
      setSaved(true);
    } catch (error) {
      setError(error);
    } finally {
      setSaving(false);
    }
  }

  if (loading) return <Spinner />;
  if (!profile) return <>
    <ErrorBanner error={error} />
    <Button onClick={() => setAttempt(attempt + 1)}>Retry profile</Button>
  </>;

  return <>
    <dl className="identity-profile">
      <div><dt>Email</dt><dd>{profile.email}</dd></div>
      <div><dt>REBOOT ID</dt><dd>{profile.id}</dd></div>
      <div><dt>Roles</dt><dd>{profile.roles.join(', ') || 'None assigned'}</dd></div>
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
  </>;
}
