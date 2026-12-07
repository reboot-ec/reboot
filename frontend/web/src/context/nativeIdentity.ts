import type { INavigator } from 'oidc-client-ts';

type BrowserRequest = { url: string; state: string };
type BrowserResult = { url: string };
type NativeWindow = Window & {
  desktopEnv?: { authenticate: (request: BrowserRequest) => Promise<BrowserResult> };
  Capacitor?: { nativePromise: (plugin: string, method: string, options: BrowserRequest) => Promise<BrowserResult> };
};

export class NativeBrowserError extends Error {}

export function nativeIdentity(client: 'MOBILE' | 'DESKTOP') {
  const bridge = window as NativeWindow;
  const open = client === 'DESKTOP'
    ? bridge.desktopEnv?.authenticate
    : bridge.Capacitor && ((request: BrowserRequest) =>
      bridge.Capacitor!.nativePromise('IdentityBrowser', 'authenticate', request));
  if (!open) throw new Error('The native authentication bridge is unavailable.');

  const navigator: INavigator = {
    async prepare() {
      return {
        async navigate({ url, state }) {
          try {
            if (!state) throw new Error('Missing OAuth request state.');
            return await open({ url, state });
          } catch {
            throw new NativeBrowserError('REBOOT did not receive a valid return from the browser. Start again from the app.');
          }
        },
        close() {},
      };
    },
    async callback() {},
  };
  const callback = client === 'DESKTOP'
    ? 'http://localhost:3000/oauth/callback'
    : 'com.reboot.mobile://oauth/callback';
  return { callback, navigator };
}
