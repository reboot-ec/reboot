import { thresholds } from './lib/reboot.js';

export { default, setup } from './lib/reboot.js';

export const options = {
  vus: 1,
  duration: '30s',
  thresholds: thresholds({ errorRate: 0.01, loginMs: 1000, readMs: 500, writeMs: 1200 }),
};
