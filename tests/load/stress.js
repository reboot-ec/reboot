import { thresholds } from './lib/reboot.js';

export { default, setup } from './lib/reboot.js';

export const options = {
  scenarios: {
    stress_spike: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { duration: '30s', target: 10 },
        { duration: '1m', target: 30 },
        { duration: '10s', target: 60 },
        { duration: '45s', target: 60 },
        { duration: '20s', target: 10 },
        { duration: '30s', target: 10 },
        { duration: '20s', target: 0 },
      ],
    },
  },
  thresholds: thresholds({ errorRate: 0.05, loginMs: 2500, readMs: 1500, writeMs: 3000 }),
};
