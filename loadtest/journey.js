// M7 user journey (SPEC.md, M7): each virtual user is one person on the sale page. They join the queue, then every
// 1 to 3 s look at the sale and ask for their place; once admitted and the sale is live, they reserve and pay. A
// user who finds it sold out keeps watching, as people do, and reserves when a unit comes back (a declined payment
// or an expired hold returns one). Ramps to PEAK_VUS (10,000) against the sale's stock (100 by default).
//
// First a warm-up (WARMUP, 45 s; 0s to skip it): a few hundred users who browse, queue and click without touching
// the stock, so the services' JIT has compiled the hot paths before the sale's users come, as on a live sale's
// services.
// Cold, the first seconds run slower (loadtest/RESULTS.md, Cold start).
//
// Thresholds are SPEC.md N5, on the sale's users only: p99 under 100 ms for reads (GET /sale, GET /queue/status), under
// 300 ms for reserve. They are the client's view: on the lab machine k6 shares the CPU with the stack and adds its own
// delay, so N5 is judged at the gateway (loadtest/edge-latency.sh, which leaves out the warm-up's ?phase=warmup).
// Run through the gateway with its per-IP rates raised: every virtual user shares the k6 container's IP
// (loadtest/run.sh does both).
import http from 'k6/http';
import { sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import exec from 'k6/execution';

const BASE = __ENV.BASE_URL || 'http://gateway:8080';
const PEAK = Number(__ENV.PEAK_VUS || 10000);
const RUN = __ENV.RUN_ID || `${Date.now()}`;
const WARMUP_S = parseInt(__ENV.WARMUP || '45s', 10);

export const options = {
  scenarios: {
    ...(WARMUP_S > 0 && {
      warmup: { executor: 'constant-vus', vus: 300, duration: `${WARMUP_S}s`, gracefulStop: '0s', exec: 'warmup' },
    }),
    users: {
      executor: 'ramping-vus',
      startTime: `${WARMUP_S > 0 ? WARMUP_S + 5 : 0}s`,
      startVUs: 0,
      stages: [
        { duration: __ENV.RAMP || '60s', target: PEAK },
        { duration: __ENV.HOLD || '120s', target: PEAK },
        { duration: '10s', target: 0 },
      ],
      gracefulRampDown: '5s',
    },
  },
  thresholds: {
    'http_req_duration{scenario:users,name:sale}': ['p(99)<100'],
    'http_req_duration{scenario:users,name:status}': ['p(99)<100'],
    'http_req_duration{scenario:users,name:reserve}': ['p(99)<300'],
    // An answer the API never gives in this journey, in either scenario: a 5xx, a 429, a timeout. None is allowed.
    unexpected: ['rate==0'],
    stock_seen: ['min>=0'],
  },
  summaryTrendStats: ['min', 'med', 'p(90)', 'p(99)', 'max', 'count'],
};

// Every status the journey can legitimately get, per call; anything else counts as unexpected.
const EXPECTED = {
  join: [200],
  sale: [200],
  status: [200],
  reserve: [201, 409, 401],
  pay: [200, 202, 402, 410],
  'warmup-reserve': [400],
  'warmup-pay': [410],
};
http.setResponseCallback(http.expectedStatuses(200, 201, 202, 400, 401, 402, 409, 410));

const unexpected = new Rate('unexpected');
const stockSeen = new Trend('stock_seen');
const saleFromCache = new Rate('sale_from_cache');
const reserveOutcome = new Counter('reserve_outcome');
const payOutcome = new Counter('pay_outcome');
const paid = new Counter('paid');

function call(name, method, path, headers) {
  // The warm-up's requests carry ?phase=warmup, so the gateway's log tells them apart (the routes ignore it).
  const phase = exec.scenario.name === 'warmup' ? `${path.includes('?') ? '&' : '?'}phase=warmup` : '';
  const res = http.request(method, `${BASE}${path}${phase}`, null, { headers, tags: { name } });
  unexpected.add(!EXPECTED[name].includes(res.status), { name });
  return res;
}

function field(res, name) {
  try {
    return res.json(name);
  } catch (e) {
    return undefined;
  }
}

const bearer = (token) => ({ Authorization: `Bearer ${token}` });

// A user before the sale's users: queues, looks, and once admitted clicks reserve with a malformed key (400: the
// token and request path run, the stock gate doesn't) and pay without a hold (410: through to order-service).
export function warmup() {
  const joined = call('join', 'POST', '/queue/join', { 'X-User-Id': `wu-${RUN}-${exec.vu.idInTest}` });
  const queueToken = field(joined, 'token');
  let access = null;
  while (queueToken) {
    sleep(0.5 + Math.random());
    call('sale', 'GET', '/sale');
    if (!access) {
      access = field(call('status', 'GET', '/queue/status', bearer(queueToken)), 'accessToken');
      continue;
    }
    call('warmup-reserve', 'POST', '/sale/reserve', { ...bearer(access), 'Idempotency-Key': 'not a key' });
    call('warmup-pay', 'POST', '/sale/pay', bearer(access));
  }
}

export default function () {
  const user = `lt-${RUN}-${exec.vu.idInTest}-${exec.vu.iterationInScenario}`;
  // A failed join is tried again by the same person after a pause, as on the sale page ("Could not join."); a rejoin
  // keeps the position.
  let queueToken = field(call('join', 'POST', '/queue/join', { 'X-User-Id': user }), 'token');
  while (!queueToken) {
    sleep(1 + Math.random() * 2);
    queueToken = field(call('join', 'POST', '/queue/join', { 'X-User-Id': user }), 'token');
  }
  let access = null;
  let done = false;

  for (;;) {
    sleep(1 + Math.random() * 2);
    const sale = call('sale', 'GET', '/sale');
    const status = field(sale, 'status');
    const stock = field(sale, 'stock');
    if (typeof stock === 'number') {
      stockSeen.add(stock);
    }
    saleFromCache.add(sale.headers['X-Cache'] === 'HIT');
    if (done) {
      continue; // paid: just keeps the page open
    }
    if (!access) {
      const place = call('status', 'GET', '/queue/status', bearer(queueToken));
      if (field(place, 'state') === 'admitted') {
        access = field(place, 'accessToken');
      }
      continue;
    }
    if (status !== 'live') {
      continue;
    }
    const reserved = call('reserve', 'POST', '/sale/reserve', {
      ...bearer(access),
      'Idempotency-Key': `${user}-${exec.vu.iterationInScenario}-${Date.now()}`,
    });
    reserveOutcome.add(1, { code: field(reserved, 'error') || String(reserved.status) });
    if (reserved.status === 401) {
      access = null; // the access token expired: ask the queue for a fresh one
      continue;
    }
    if (reserved.status !== 201 && field(reserved, 'error') !== 'already_reserved') {
      continue;
    }
    for (let attempt = 0; attempt < 30; attempt++) {
      const pay = call('pay', 'POST', '/sale/pay', bearer(access));
      if (pay.status === 202) {
        sleep(1);
        continue;
      }
      payOutcome.add(1, { code: field(pay, 'error') || String(pay.status) });
      if (pay.status === 200) {
        paid.add(1);
        done = true;
      }
      break; // declined or expired: the unit went back, and so does the user, to watching
    }
  }
}
