import http from 'k6/http';
import { check } from 'k6';

/**
 * Skenario 3 — Beban campuran untuk angka acuan antar-rilis.
 *
 * Setiap VU punya dompet sendiri: 1 checkout, 1 daftar akun, 1 daftar transaksi per putaran.
 *   k6 run -e VUS=20 -e DURATION=40s loadtest/k6/baseline.js
 */
const VUS = Number(__ENV.VUS || 20);
const BASE = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1`;
const PRICE = 10000;

export const options = {
  scenarios: {
    mixed: { executor: 'constant-vus', vus: VUS, duration: __ENV.DURATION || '40s' },
  },
  thresholds: {
    http_req_failed: ['rate<0.001'],
    'http_req_duration{name:checkout}': ['p(95)<500'],
    'http_req_duration{name:accounts}': ['p(95)<300'],
    'http_req_duration{name:transactions}': ['p(95)<300'],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

function params(token, name, key) {
  const headers = { 'Content-Type': 'application/json', Authorization: `Bearer ${token}` };
  if (key) headers['X-Idempotency-Key'] = key;
  return { headers, tags: { name } };
}

export function setup() {
  const token = http.post(`${BASE}/auth/login`,
    JSON.stringify({ username: __ENV.ADMIN_USER || 'admin', password: __ENV.ADMIN_PASSWORD || 'admin123' }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'setup' } }).json('accessToken');
  if (!token) throw new Error('Login admin gagal');
  const run = `k6-base-${Date.now()}`;
  for (let vu = 1; vu <= VUS; vu += 1) {
    const res = http.post(`${BASE}/ledger/accounts`, JSON.stringify({
      ownerId: `${run}-${vu}`, accountName: 'k6 baseline', accountType: 'LIABILITY',
      currency: 'IDR', initialBalance: 1000000000,
    }), params(token, 'setup', `${run}-acc-${vu}`));
    if (res.status !== 201) throw new Error(`Gagal membuat akun: ${res.status} ${res.body}`);
  }
  return { token, run };
}

export default function ({ token, run }) {
  const ownerId = `${run}-${__VU}`;
  const key = `${run}-${__VU}-${__ITER}`;
  const paid = http.post(`${BASE}/ledger/checkout`, JSON.stringify({
    ownerId, merchantId: __ENV.MERCHANT_ID || 'merch-001', totalAmount: PRICE, currency: 'IDR',
    idempotencyKey: key, tenders: [{ currency: 'IDR', amount: PRICE, description: 'k6' }],
  }), params(token, 'checkout', key));
  check(paid, { 'checkout 200': (r) => r.status === 200 });
  check(http.get(`${BASE}/ledger/accounts?ownerId=${ownerId}`, params(token, 'accounts')),
    { 'akun 200': (r) => r.status === 200 });
  check(http.get(`${BASE}/ledger/transactions?ownerId=${ownerId}&size=10`, params(token, 'transactions')),
    { 'transaksi 200': (r) => r.status === 200 });
}
