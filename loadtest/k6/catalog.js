import http from 'k6/http';
import { check } from 'k6';

/**
 * Skenario 4 — Katalog dengan data simulasi (deploy/seed-simulation.sh). Pembeli membuka rak satu toko acak, pindah
 * halaman, mencari, dan membuka detail produk beserta daftar tokonya.
 *   k6 run -e VUS=30 -e DURATION=30s loadtest/k6/catalog.js
 */
const BASE = `${__ENV.BASE_URL || 'http://localhost:8080'}/api/v1`;
const CATEGORIES = ['', 'Sembako', 'Minuman', 'Makanan', 'Snack', 'Perawatan'];
const WORDS = ['beras', 'kopi', 'mi goreng', 'susu', 'sabun', 'keripik', 'cemara', 'indomie'];

export const options = {
  scenarios: { browse: { executor: 'constant-vus', vus: Number(__ENV.VUS || 30), duration: __ENV.DURATION || '30s' } },
  thresholds: {
    http_req_failed: ['rate<0.001'],
    'http_req_duration{name:shelf}': ['p(95)<200'],
    'http_req_duration{name:search}': ['p(95)<200'],
    'http_req_duration{name:product}': ['p(95)<200'],
    'http_req_duration{name:availability}': ['p(95)<200'],
  },
  summaryTrendStats: ['avg', 'med', 'p(95)', 'p(99)', 'max'],
};

const pick = (list) => list[Math.floor(Math.random() * list.length)];

export function setup() {
  const token = http.post(`${BASE}/auth/login`,
    JSON.stringify({ username: __ENV.LOGIN_USER || 'customer', password: __ENV.LOGIN_PASSWORD || 'customer123' }),
    { headers: { 'Content-Type': 'application/json' }, tags: { name: 'setup' } }).json('accessToken');
  if (!token) throw new Error('Login gagal');
  const stores = http.get(`${BASE}/locations?type=STORE`,
    { headers: { Authorization: `Bearer ${token}` }, tags: { name: 'setup' } }).json().map((store) => store.id);
  return { token, stores };
}

export default function ({ token, stores }) {
  const get = (name, path) => {
    const res = http.get(`${BASE}${path}`, { headers: { Authorization: `Bearer ${token}` }, tags: { name } });
    check(res, { [`${name} 200`]: (r) => r.status === 200 });
    return res;
  };
  const store = pick(stores);
  const category = pick(CATEGORIES);
  const shelf = `/products?locationId=${store}${category && `&category=${category}`}`;
  get('shelf', `${shelf}&page=0`);
  const products = get('shelf', `${shelf}&page=${Math.floor(Math.random() * 3)}`).json('content');
  get('search', `/products?locationId=${store}&q=${encodeURIComponent(pick(WORDS))}`);
  const sku = products.length ? pick(products).sku : 'beras-pandan-5kg';
  get('product', `/products/${sku}?locationId=${store}`);
  get('availability', `/products/${sku}/availability`);
}
