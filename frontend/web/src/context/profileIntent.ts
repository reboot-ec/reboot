export type ProfileIntent = 'citizen' | 'representative';
export type ProfileType = 'CITIZEN' | 'ORG_REPRESENTATIVE';

export function getProfileType(userId: string, registration?: { userId: string; intent: ProfileIntent }): ProfileType {
  const intent = registration?.userId === userId ? registration.intent : getProfileIntent(userId);
  return intent === 'representative' ? 'ORG_REPRESENTATIVE' : 'CITIZEN';
}

export function saveProfileIntent(userId: string, intent: ProfileIntent) {
  try {
    localStorage.setItem(`reboot.profileIntent.${userId}`, intent);
  } catch {
    // Registration also carries the preference in navigation state.
  }
}

export function getProfileIntent(userId: string): ProfileIntent | null {
  try {
    const intent = localStorage.getItem(`reboot.profileIntent.${userId}`);
    if (intent === 'citizen' || intent === 'representative') return intent;
  } catch {
    // The current session can continue with an in-memory preference.
  }
  return null;
}
