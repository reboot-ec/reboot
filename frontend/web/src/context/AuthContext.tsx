import { createContext, useCallback, useContext, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import type { AuthTokens, LoginCredentials, Organization, User } from '@reboot/shared-types';
import { organizationService } from '@reboot/api-client';
import { getProfileType } from './profileIntent';
import type { ProfileType } from './profileIntent';
import { api, identity } from './api';

interface AuthContextValue {
  user: User | null;
  loading: boolean;
  sessionError: unknown;
  login: (credentials: LoginCredentials) => Promise<void>;
  profileType: ProfileType | null;
  profilePath?: string;
  organizationId: string | null;
  organizationStatus: Organization['status'] | null;
  organizationPending: boolean;
  organizationError: unknown;
  refreshOrganization: () => void;
  logout: () => Promise<void>;
  request: typeof api.request;
}

type AccountSession = Pick<AuthContextValue, 'user' | 'loading' | 'sessionError' | 'login' | 'logout' | 'request' | 'profileType' | 'profilePath'>;

interface StoredSession {
  tokens: AuthTokens;
  expiresAt: number;
}

const storageKey = 'reboot.session';
const AuthContext = createContext<AuthContextValue | null>(null);

function readSession(): StoredSession | null {
  try {
    const saved: StoredSession | null = JSON.parse(sessionStorage.getItem(storageKey) ?? 'null');
    if (typeof saved?.tokens?.accessToken === 'string' && saved.tokens.accessToken &&
        typeof saved.tokens.refreshToken === 'string' && saved.tokens.refreshToken &&
        Number.isFinite(saved.tokens.expiresIn) && saved.tokens.expiresIn > 0 &&
        Number.isFinite(saved.expiresAt)) return saved;
  } catch {
    // The browser can deny storage access.
  }
  return null;
}

function persistSession(session: StoredSession | null) {
  try {
    if (session) sessionStorage.setItem(storageKey, JSON.stringify(session));
    else sessionStorage.removeItem(storageKey);
  } catch {
    // Authentication can continue in memory.
  }
}

export function AuthProvider({ children }: { children: ReactNode }) {
  const [initialSession] = useState(readSession);
  const [session, setSession] = useState(initialSession);
  const [user, setUser] = useState<User | null>(null);
  const [profileType, setProfileType] = useState<ProfileType | null>(null);
  const [loading, setLoading] = useState(Boolean(initialSession));
  const [sessionError, setSessionError] = useState<unknown>(null);

  const syncSession = useCallback(() => {
    const tokens = api.getTokens();
    if (!tokens) {
      setUser(null);
      setProfileType(null);
    }
    setSession(current => {
      if (current?.tokens === tokens || (!current && !tokens)) return current;
      return tokens ? { tokens, expiresAt: Date.now() + tokens.expiresIn * 1000 } : null;
    });
  }, []);

  useEffect(() => {
    if (!initialSession) return;
    const controller = new AbortController();
    api.setTokens(initialSession.tokens);

    identity.me(controller.signal).then(
      profile => {
        if (!controller.signal.aborted) {
          setUser(profile);
          setProfileType(getProfileType(profile));
        }
      },
      error => {
        if (controller.signal.aborted) return;
        setSessionError(error);
        api.setTokens(null);
      },
    ).finally(() => {
      if (controller.signal.aborted) return;
      syncSession();
      setLoading(false);
    });
    return () => controller.abort();
  }, [initialSession, syncSession]);

  useEffect(() => {
    persistSession(session);
  }, [session]);

  useEffect(() => {
    if (!session || !user || loading) return;
    let active = true;
    let expectedTokens: AuthTokens | null = session.tokens;
    const timer = window.setTimeout(async () => {
      if (api.getTokens() !== session.tokens) {
        syncSession();
        return;
      }
      try {
        await identity.refresh();
        if (!active) return;
        expectedTokens = api.getTokens();
        const refreshed = await identity.me();
        if (refreshed.id !== user.id) throw new Error('Could not verify your account.');
        if (active && expectedTokens === api.getTokens()) {
          setUser(refreshed);
          setProfileType(getProfileType(refreshed));
        }
      } catch (error) {
        if (active && (!api.getTokens() || api.getTokens() === expectedTokens)) {
          api.setTokens(null);
          setSessionError(error);
        }
      } finally {
        if (active) syncSession();
      }
    }, Math.max(0, session.expiresAt - Date.now()));
    return () => {
      active = false;
      window.clearTimeout(timer);
    };
  }, [session, user, loading, syncSession]);

  async function login(credentials: LoginCredentials) {
    const { user: authenticated, ...tokens } = await identity.login(credentials);
    api.setTokens(tokens);
    try {
      const profile = await identity.me();
      if (profile.id !== authenticated.id) throw new Error('Could not verify your account.');
      setSessionError(null);
      setUser(profile);
      setProfileType(getProfileType(profile));
    } catch (failure) {
      api.setTokens(null);
      throw failure;
    } finally {
      syncSession();
    }
  }

  const request = useCallback(async <T,>(...args: Parameters<typeof api.request>) => {
    try {
      return await api.request<T>(...args);
    } catch (error) {
      if (!api.getTokens()) setSessionError(error);
      throw error;
    } finally {
      syncSession();
    }
  }, [syncSession]);

  async function logout() {
    try {
      await identity.logout();
      setSessionError(null);
    } finally {
      api.setTokens(null);
      syncSession();
    }
  }

  return <AccountProvider key={user?.id} session={{ user, loading, sessionError, login, logout, request, profileType }}>
    {children}
  </AccountProvider>;
}

export function AccountProvider({ session, children }: {
  session: AccountSession;
  children: ReactNode;
}) {
  const { profileType, user, request } = session;
  const [organizationVersion, setOrganizationVersion] = useState(0);
  const [organization, setOrganization] = useState<{ account: User; version: number; data?: Organization; error?: unknown }>();
  const membershipUserId = profileType === 'ORG_REPRESENTATIVE' ? user?.id : undefined;
  useEffect(() => {
    if (!membershipUserId || !user) return;
    const controller = new AbortController();
    const service = organizationService({ request });
    service.listMine(0, 1, controller.signal).then(
      result => {
        if (!controller.signal.aborted) setOrganization({ account: user, version: organizationVersion, data: result.items.find(item => item.status === 'ACTIVE') });
      },
      error => {
        if (!controller.signal.aborted) setOrganization({ account: user, version: organizationVersion, error });
      },
    );
    return () => controller.abort();
  }, [membershipUserId, organizationVersion, request, user]);

  useEffect(() => {
    if (!membershipUserId) return;
    const refresh = () => setOrganizationVersion(version => version + 1);
    window.addEventListener('focus', refresh);
    return () => window.removeEventListener('focus', refresh);
  }, [membershipUserId]);

  const currentOrganization = membershipUserId && organization && organization.account === user &&
    organization.version === organizationVersion ? organization : undefined;

  return <AuthContext.Provider value={{
    ...session,
    organizationId: currentOrganization?.data?.id ?? null,
    organizationStatus: currentOrganization?.data?.status ?? null,
    organizationPending: Boolean(membershipUserId && !currentOrganization),
    organizationError: currentOrganization?.error,
    refreshOrganization: () => setOrganizationVersion(version => version + 1),
  }}>{children}</AuthContext.Provider>;
}

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth requires AuthProvider');
  return context;
}
