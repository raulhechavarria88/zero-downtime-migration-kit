// Steady mixed traffic against the punch API. Run it for the whole migration:
//   k6 run load/k6/punch-load.js
// The run fails if any request errors or p95 latency crosses the threshold,
// which is the "zero downtime" claim turned into a pass/fail check.
import http from 'k6/http';
import { check } from 'k6';

const BASE = __ENV.BASE_URL || 'http://localhost:8080';
const ZONES = ['America/New_York', 'America/Chicago', 'America/Los_Angeles', 'UTC'];

export const options = {
  scenarios: {
    punches: {
      executor: 'constant-arrival-rate',
      rate: Number(__ENV.RATE || 200),          // requests per second (guess: tune to your laptop)
      timeUnit: '1s',
      duration: __ENV.DURATION || '10m',
      preAllocatedVUs: 50,
      maxVUs: 200,
    },
  },
  thresholds: {
    http_req_failed: ['rate==0'],
    http_req_duration: ['p(95)<250'],           // guess: adjust after the first baseline run
  },
};

const json = { headers: { 'Content-Type': 'application/json' } };

function randomPunch() {
  const minutes = Math.floor(Math.random() * 60 * 24 * 60);
  return JSON.stringify({
    employeeCode: 'E' + Math.floor(Math.random() * 5000),
    punchedAt: new Date(Date.UTC(2026, 2, 1) + minutes * 60000).toISOString(),
    siteZone: ZONES[Math.floor(Math.random() * ZONES.length)],
    type: Math.random() < 0.5 ? 'IN' : 'OUT',
  });
}

export default function () {
  const roll = Math.random();
  if (roll < 0.5) {
    const res = http.post(`${BASE}/punches`, randomPunch(), json);
    check(res, { created: (r) => r.status === 201 });
  } else if (roll < 0.85) {
    const res = http.get(`${BASE}/punches?employee=E${Math.floor(Math.random() * 5000)}`);
    check(res, { listed: (r) => r.status === 200 });
  } else if (roll < 0.97) {
    const id = 1 + Math.floor(Math.random() * Number(__ENV.SEEDED_ROWS || 1000000));
    // 404 is a correct answer for a punch that a previous iteration deleted.
    const res = http.put(`${BASE}/punches/${id}`, randomPunch(),
      Object.assign({ responseCallback: http.expectedStatuses(200, 404) }, json));
    check(res, { corrected: (r) => r.status === 200 || r.status === 404 });
  } else {
    const id = 1 + Math.floor(Math.random() * Number(__ENV.SEEDED_ROWS || 1000000));
    const res = http.del(`${BASE}/punches/${id}`);
    check(res, { deleted: (r) => r.status === 204 });
  }
}
