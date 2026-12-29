import http from 'k6/http';
import { check, sleep } from 'k6';

const auth = { Authorization: `Bearer ${__ENV.TOKEN}` };
const FLIGHT = __ENV.FLIGHT || 'http://flight-operations:8080';
const AIRPORTS = __ENV.AIRPORTS || 'http://airports-routes:8083';
const AIRCRAFT = __ENV.AIRCRAFT || 'http://aircraft-maintenance:8081';

export const options = {
  scenarios: {
    reads: { executor: 'constant-vus', vus: 6, duration: '2m', exec: 'reads' },
    flights: { executor: 'constant-arrival-rate', rate: 1, timeUnit: '5s', duration: '2m',
               preAllocatedVUs: 2, exec: 'flights' },
  },
  thresholds: {
    'http_req_failed': ['rate<0.005'],
    'http_req_duration{service:flight}': ['p(95)<1000'],
    'http_req_duration{service:airports}': ['p(95)<500'],
    'http_req_duration{service:aircraft}': ['p(95)<500'],
  },
};

function get(url, service) {
  const res = http.get(url, { headers: auth, tags: { service } });
  check(res, { [`${service} 200`]: (r) => r.status === 200 });
}

export function reads() {
  get(`${FLIGHT}/api/scheduled-flights/aircraft/CS-TPA`, 'flight');
  get(`${AIRPORTS}/api/airports/OPO`, 'airports');
  get(`${AIRCRAFT}/api/v3/aircraft/CS-TPA/state`, 'aircraft');
  sleep(1);
}

export function flights() {
  const two = (n) => String(1 + Math.floor(Math.random() * n)).padStart(2, '0');
  const year = 2100 + Math.floor(Math.random() * 800);
  const body = JSON.stringify({ routeId: 'RT-OPOLIS', registrationNumber: 'CS-TPA',
    scheduledDateTime: `${year}-${two(12)}-${two(28)}T10:00:00` });
  const res = http.post(`${FLIGHT}/api/v3/scheduled-flights`, body,
    { headers: { ...auth, 'Content-Type': 'application/json' }, tags: { service: 'flight' } });
  check(res, { 'saga started 202': (r) => r.status === 202 });
}