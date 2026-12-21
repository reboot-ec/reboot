import type { User } from '@reboot/shared-types';

export type ProfileIntent = 'citizen' | 'representative';
export type ProfileType = 'CITIZEN' | 'ORG_REPRESENTATIVE';

export function getProfileType(user: User): ProfileType | null {
  if (user.status !== 'ACTIVE' || user.classificationStatus !== 'VERIFIED' || user.firstSelectionEligible !== false) return null;
  if (user.accountCategory === 'INDIVIDUAL') return 'CITIZEN';
  if (user.accountCategory === 'ORGANIZATIONAL') return 'ORG_REPRESENTATIVE';
  return null;
}
