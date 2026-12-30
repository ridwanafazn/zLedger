import http from 'k6/http';
import exec from 'k6/execution';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

/**
 * Skenario 5 — Pesanan. Mendaftarkan BUYERS akun baru, jadi jangan dijalankan ke server publik.
 *
 *   MODE=race    1.000 akun berebut 100 barang di satu toko: tepat 100 yang boleh berhasil.
 *   MODE=steady  belanja biasa, 1 sampai 3 jenis barang di toko acak.
 *
 *   MODE=steady RATE=30   30 pesanan per detik, seberapa pun lambatnya server, setelah pemanasan WARMUP. Untuk membandingkan versi.
 *
 *   k6 run -e MODE=race -e OWNER_ADMIN_PASSWORD=... loadtest/k6/orders.js
 */
const BASE = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1`;
const RACE = (__ENV.MODE || 'race') === 'race';
const BUYERS = Number(__ENV.BUYERS || (RACE ? 1000 : 200));
const STOCK = 100;
const VUS = Number(__ENV.VUS || (RACE ? 200 : 30));

const RATE = Number(__ENV.RATE || 0);
const WARMUP = __ENV.WARMUP || '30s';
const at = (rate, duration, more) => (
  { executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration, preAllocatedVUs: 100, maxVUs: 300, ...more });
// Dengan RATE, pemanasan tidak ikut dihitung.
const measured = RATE ? 'scenario:orders,' : '';

const paid = new Counter('orders_paid');
const soldOut = new Counter('orders_sold_out');
const broke = new Counter('orders_without_balance');
const other = new Counter('orders_failed');

export const options = {
  setupTimeout: '5m',
  scenarios: RATE ? { warmup: at(RATE, WARMUP), orders: at(RATE, __ENV.DURATION || '45s', { startTime: WARMUP }) } : {
    orders: RACE
      ? { executor: 'per-vu-iterations', vus: VUS, iterations: BUYERS / VUS, maxDuration: '2m' }
      : { executor: 'constant-vus', vus: VUS, duration: __ENV.DURATION || '30s' },
  },
  thresholds: {
    orders_failed: ['count==0'],
    ...(RACE
      ? { orders_paid: [`count==${STOCK}`], orders_sold_out: [`count==${BUYERS - STOCK}`] }
      : { [`http_req_duration{${measured}name:order}`]: ['p(95)<500'], [`http_req_duration{${measured}name:pay}`]: ['p(95)<500'] }),
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

// Ditolak karena stok atau saldo habis adalah jawaban yang benar, bukan kegagalan.
http.setResponseCallback(http.expectedStatuses({ min: 200, max: 299 }, 400, 409));

const pick = (list) => list[Math.floor(Math.random() * list.length)];
const id = () => `${Date.now().toString(36)}-${Math.random().toString(36).slice(2)}`;
const send = (method, name, path, token, body) =>
  http.request(method, `${BASE}${path}`, body && JSON.stringify(body), {
    headers: { 'Content-Type': 'application/json', 'X-Idempotency-Key': id(), ...(token && { Authorization: `Bearer ${token}` }) },
    tags: { name },
  });

function register() {
  const run = id().slice(0, 8);
  const headers = { headers: { 'Content-Type': 'application/json' }, tags: { name: 'setup' } };
  const tokens = [];
  for (let from = 0; from < BUYERS; from += 50) {
    const accounts = Array.from({ length: Math.min(50, BUYERS - from) }, (_, i) =>
      JSON.stringify({ username: `uji-${run}-${from + i}`, password: 'rahasia123' }));
    http.batch(accounts.map((body) => ['POST', `${BASE}/auth/register`, body, headers]));
    http.batch(accounts.map((body) => ['POST', `${BASE}/auth/login`, body, headers]))
      .forEach((res) => tokens.push(res.json('accessToken')));
  }
  if (tokens.some((token) => !token)) throw new Error('Sebagian akun gagal dibuat');
  return tokens;
}

export function setup() {
  const tokens = register();
  const stores = send('GET', 'setup', '/locations?type=STORE', tokens[0]).json().map((store) => store.id);
  if (!RACE) return { tokens, stores };

  const admin = send('POST', 'setup', '/auth/login', null,
    { username: __ENV.ADMIN_USER || 'owner-admin', password: __ENV.OWNER_ADMIN_PASSWORD }).json('accessToken');
  const sku = `rebutan-${id().slice(0, 8)}`;
  const store = stores[0];
  const made = send('POST', 'setup', '/products', admin,
    { sku, name: 'Barang rebutan', category: 'Sembako', unit: '1 pcs', price: 10000 });
  const stocked = send('POST', 'setup', '/stock/opening', admin, { locationId: store, items: [{ sku, quantity: STOCK }] });
  if (made.status >= 300 || stocked.status >= 300) throw new Error(`Barang uji gagal: ${made.body} ${stocked.body}`);
  return { tokens, stores: [store], sku };
}

export default function ({ tokens, stores, sku }) {
  // Penanda awal pengukuran, supaya CPU server bisa dibaca pada rentang yang sama.
  if (RATE && exec.scenario.name === 'orders' && exec.scenario.iterationInTest === 0) console.log('MULAI');
  const token = RACE ? tokens[exec.scenario.iterationInTest] : pick(tokens);
  const store = pick(stores);
  let items = [{ sku, price: 10000, quantity: 1 }];
  if (!RACE) {
    const shelf = send('GET', 'shelf', `/products?locationId=${store}&page=${Math.floor(Math.random() * 5)}`, token)
      .json('content').filter((product) => product.availability === 'AVAILABLE' && product.price < 60000);
    if (!shelf.length) return;
    items = [...new Map([1, 2, 3].slice(0, 1 + Math.floor(Math.random() * 3)).map(() => pick(shelf))
      .map((product) => [product.sku, { sku: product.sku, price: product.price, quantity: 1 }])).values()];
  }
  const total = items.reduce((sum, item) => sum + item.price * item.quantity, 0);
  const order = send('POST', 'order', '/orders', token, {
    locationId: store, fulfillment: 'PICKUP', expectedTotal: total,
    items: items.map((item) => ({ sku: item.sku, quantity: item.quantity })),
  });
  if (order.status !== 201) {
    (order.json('errorCode') === 'STOCK_INSUFFICIENT' ? soldOut : other).add(1);
    return;
  }
  const payment = send('POST', 'pay', `/orders/${order.json('id')}/pay`, token, { idr: total, points: 0 });
  check(payment, { 'lunas atau saldo habis': (r) => r.status === 200 || r.json('errorCode') === 'BALANCE_INSUFFICIENT' });
  // 200 dengan status lain berarti pembayarannya masih diproses.
  if (payment.status === 200 && payment.json('status') === 'PAID') paid.add(1);
  else if (payment.json('errorCode') === 'BALANCE_INSUFFICIENT') {
    broke.add(1);
    send('POST', 'cancel', `/orders/${order.json('id')}/cancel`, token, {});
  } else other.add(1);
}
