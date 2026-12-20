import { createApiClient, detectClientType } from '@reboot/api-client';
import type { User as Profile } from '@reboot/shared-types';
import { UserManager, WebStorageStateStore } from 'oidc-client-ts';
import type { User } from 'oidc-client-ts';
import { nativeIdentity } from './nativeIdentity';

const issuer = import.meta.env.VITE_IDENTITY_OIDC_ISSUER?.trim();
const clientId = import.meta.env.VITE_IDENTITY_OIDC_CLIENT_ID?.trim();
export const identityOidcConfigured = Boolean(issuer || clientId);

const profileApi = createApiClient({
  VITE_API_BASE_URL: import.meta.env.VITE_API_BASE_URL,
  VITE_IDENTITY_API_URL: import.meta.env.VITE_IDENTITY_API_URL,
  VITE_ORGANIZATION_API_URL: import.meta.env.VITE_ORGANIZATION_API_URL,
  VITE_DEVICE_API_URL: import.meta.env.VITE_DEVICE_API_URL,
  VITE_PUBLICATION_API_URL: import.meta.env.VITE_PUBLICATION_API_URL,
});

export function oidcRequest<T>(user: User, ...[path, options]: Parameters<typeof profileApi.request>) {
  profileApi.setTokens({ accessToken: user.access_token, refreshToken: '', expiresIn: user.expires_in ?? 0 });
  return profileApi.request<T>(path, { ...options, retryUnauthorized: false });
}

export function createIdentitySession() {
  if (!issuer || !clientId || !window.isSecureContext) {
    throw new Error('Identity requires an issuer, a client ID and HTTPS or localhost.');
  }

  const authority = new URL(issuer);
  if (authority.protocol !== 'https:' || authority.username || authority.password || authority.search || authority.hash) {
    throw new Error('Configure an HTTPS Keycloak issuer.');
  }

  const type = detectClientType();
  const native = type === 'WEB' ? null : nativeIdentity(type);
  const home = new URL(import.meta.env.BASE_URL, window.location.origin);
  if (import.meta.env.MODE === 's3' && window.location.pathname === '/index.html') {
    home.pathname = '/index.html';
  }
  const callback = new URL(import.meta.env.VITE_IDENTITY_OIDC_REDIRECT_URI || (
    import.meta.env.MODE === 's3' ? home.href : new URL('auth/callback', home).href
  ));
  if (!native && (callback.origin !== home.origin || callback.search || callback.hash)) {
    throw new Error('Configure a callback on the same origin without a query or fragment.');
  }
  const signedOut = new URL(home);
  signedOut.searchParams.set('signed-out', '1');
  const storage = new WebStorageStateStore({ store: window.sessionStorage, prefix: 'reboot.identity.' });
  const manager = new UserManager({
    authority: authority.href.replace(/\/$/, ''),
    client_id: clientId,
    redirect_uri: native?.callback ?? callback.href,
    post_logout_redirect_uri: native?.callback ?? signedOut.href,
    popup_redirect_uri: native?.callback,
    popup_post_logout_redirect_uri: native?.callback,
    response_type: 'code',
    scope: 'openid profile email',
    userStore: storage,
    stateStore: storage,
    automaticSilentRenew: false,
    monitorSession: false,
  }, undefined, native?.navigator);

  let initialization: Promise<User | null> | undefined;

  function returnPath() {
    const current = new URL(window.location.href);
    if (current.pathname === home.pathname && current.searchParams.get('signed-out') === '1') {
      return '/';
    }
    if (current.pathname === callback.pathname && (
      current.searchParams.has('code') || current.searchParams.has('error') || current.searchParams.has('state')
    )) {
      return '/login';
    }
    return null;
  }

  async function initialize() {
    const current = new URL(window.location.href);
    const destination = returnPath();
    if (destination === '/') {
      try {
        await manager.signoutRedirectCallback(current.href);
      } finally {
        await manager.removeUser();
        window.history.replaceState(window.history.state, '', home);
      }
      return null;
    }
    if (destination === '/login') {
      try {
        return await manager.signinRedirectCallback(current.href);
      } finally {
        window.history.replaceState(window.history.state, '', home);
      }
    }

    const user = await manager.getUser();
    if (user?.expired) {
      if (user.refresh_token) {
        try {
          return await manager.signinSilent();
        } catch {
          await manager.removeUser();
          return null;
        }
      }
      await manager.removeUser();
      return null;
    }
    return user;
  }

  return {
    manager,
    isNative: Boolean(native),
    returnPath,
    start: () => initialization ??= initialize(),
    async signIn() {
      if (native) {
        const user = await manager.signinPopup();
        if (user.refresh_token) manager.startSilentRenew();
      } else await manager.signinRedirect();
    },
    async register() {
      if (native) {
        const user = await manager.signinPopup({ prompt: 'create' });
        if (user.refresh_token) manager.startSilentRenew();
      } else await manager.signinRedirect({ prompt: 'create' });
    },
    async signOut(user: User) {
      manager.stopSilentRenew();
      try {
        if (native) await manager.signoutPopup({ id_token_hint: user.id_token });
        else await manager.signoutRedirect({ id_token_hint: user.id_token });
      } finally {
        await manager.removeUser();
      }
    },
  };
}

export async function identityProfile(user: User, options: {
  signal?: AbortSignal;
  fullName?: string;
} = {}) {
  const response = await oidcRequest<Profile>(user, '/api/v1/identity/me', {
    signal: options.signal,
    ...(options.fullName === undefined ? {} : { method: 'PATCH', json: { fullName: options.fullName } }),
  });
  if (!response?.data) throw new Error('Identity did not return a profile.');
  return response.data;
}
