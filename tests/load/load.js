import { thresholds } from './lib/reboot.js';

export { default, setup } from './lib/reboot.js';

export const options = {
  scenarios: {
    steady_load: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '1m', target: 10 },
        { duration: '3m', target: 10 },
        { duration: '1m', target: 0 },
      ],
    },
  },
  thresholds: thresholds({ errorRate: 0.01, loginMs: 1200, readMs: 750, writeMs: 1500 }),
};
