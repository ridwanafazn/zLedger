"""Skenario 15: komponen dimatikan saat 20 pembeli sedang memesan dan membayar.

    python loadtest/chaos.py [--project zlt] [--url http://127.0.0.1:18080] [gangguan ...]

Hanya untuk stack uji: skrip ini mematikan container dan mendaftarkan akun baru. Perlu OWNER_ADMIN_PASSWORD.
Pembeli mengulang permintaan yang gagal dengan kunci yang sama, seperti aplikasi kiosk. Setelah gangguan, setiap akun dicocokkan
di database: satu kunci satu pesanan, saldo berkurang tepat sebanyak pesanan yang lunas, dan poinnya masuk semua.
"""
import argparse
import collections
import json
import os
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.request
import uuid

PRICE, BUYERS, BEFORE, AFTER = 1000, 20, 8, 12


def docker(*args, check=True):
    done = subprocess.run(['docker', *args], capture_output=True, text=True, encoding='utf8')
    if check and done.returncode:
        sys.exit(f'docker {" ".join(args)}: {done.stderr}')
    return done.stdout.strip()


FAULTS = {  # nama: (lama, mulai, selesai)
    'aplikasi-mati': (3, lambda c: docker('kill', c('app')), lambda c: docker('start', c('app'))),
    'postgres-mati': (15, lambda c: docker('kill', c('postgres')), lambda c: docker('start', c('postgres'))),
    'postgres-beku': (20, lambda c: docker('pause', c('postgres')), lambda c: docker('unpause', c('postgres'))),
    'redis-mati': (20, lambda c: docker('kill', c('redis')), lambda c: docker('start', c('redis'))),
    'redis-beku': (20, lambda c: docker('pause', c('redis')), lambda c: docker('unpause', c('redis'))),
    'redis-kosong': (1, lambda c: docker('exec', c('redis'), 'redis-cli', 'FLUSHALL'), lambda c: None),
    'kafka-mati': (30, lambda c: docker('kill', c('kafka')), lambda c: docker('start', c('kafka'))),
}


class Api:
    def __init__(self, url):
        self.base = url + '/api/v1'

    def __call__(self, method, path, body=None, token=None, key=None, timeout=15):
        headers = {'Content-Type': 'application/json', 'X-Idempotency-Key': key or uuid.uuid4().hex}
        if token:
            headers['Authorization'] = 'Bearer ' + token
        request = urllib.request.Request(self.base + path, None if body is None else json.dumps(body).encode(), headers,
                                         method=method)
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return response.status, json.loads(response.read() or b'null')
        except urllib.error.HTTPError as error:
            text = error.read()
            try:
                return error.code, json.loads(text)
            except ValueError:
                return error.code, {}
        except (OSError, ValueError) as error:
            slow = isinstance(error, TimeoutError) or 'timed out' in str(error)
            return 0, {'errorCode': 'TANPA_JAWABAN' if slow else 'TIDAK_TERHUBUNG'}

    def must(self, *args, **kwargs):
        status, body = self(*args, **kwargs)
        if status not in (200, 201):
            sys.exit(f'{args[:2]} -> {status} {body}')
        return body


def run(name, api, container, admin_password):
    print(f'== {name}', flush=True)
    seconds, start, heal = FAULTS[name]
    admin = api.must('POST', '/auth/login', {'username': 'owner-admin', 'password': admin_password})['accessToken']
    store = next(s['id'] for s in api.must('GET', '/locations?type=STORE', token=admin))
    sku = 'kacau-' + uuid.uuid4().hex[:8]
    api.must('POST', '/products', {'sku': sku, 'name': 'Barang uji', 'category': 'Sembako', 'unit': '1 pcs', 'price': PRICE},
             admin)
    api.must('POST', '/stock/opening', {'locationId': store, 'items': [{'sku': sku, 'quantity': 50000}]}, admin)
    prefix = 'kacau-' + uuid.uuid4().hex[:8]
    tokens = {}
    for i in range(BUYERS):
        login = {'username': f'{prefix}-{i}', 'password': 'rahasia123'}
        api.must('POST', '/auth/register', login)
        tokens[login['username']] = api.must('POST', '/auth/login', login)['accessToken']

    stop, lock = threading.Event(), threading.Lock()
    paid, errors, slowest, keys, stuck = [], collections.Counter(), [0.0], collections.Counter(), []

    def persist(who, method, path, body, key):
        """Diulang sampai ada jawaban pasti, paling lama tiga menit."""
        deadline = time.time() + 180
        while time.time() < deadline:
            began = time.time()
            status, answer = api(method, path, body, tokens[who], key)
            with lock:
                slowest[0] = max(slowest[0], time.time() - began)
                if status not in (200, 201):
                    errors[f"{status} {(answer or {}).get('errorCode')}"] += 1
            if status in (200, 201) and answer.get('status') in ('PENDING_PAYMENT', 'PAID') and not (
                    path.endswith('/pay') and answer['status'] != 'PAID'):
                return answer
            time.sleep(1)
        stuck.append((who, path, status, answer))
        return None

    def shop(who):
        while not stop.is_set():
            with lock:
                keys[who] += 1
            order = persist(who, 'POST', '/orders', {'locationId': store, 'fulfillment': 'PICKUP', 'expectedTotal': PRICE,
                                                     'items': [{'sku': sku, 'quantity': 1}]}, uuid.uuid4().hex)
            if order and persist(who, 'POST', f"/orders/{order['id']}/pay", {'idr': PRICE, 'points': 0}, uuid.uuid4().hex):
                with lock:
                    paid.append(time.time())
            time.sleep(0.5)

    threads = [threading.Thread(target=shop, args=(who,)) for who in tokens]
    for thread in threads:
        thread.start()
    time.sleep(BEFORE)
    broken = time.time()
    start(container)
    time.sleep(seconds)
    heal(container)
    healed = time.time()
    while time.time() - healed < 150 and not any(t > healed + 1 for t in list(paid)):
        time.sleep(0.2)
    time.sleep(AFTER)
    stop.set()
    for thread in threads:
        thread.join()

    during = sum(broken + 1 < t < healed for t in paid)
    first = min((t for t in paid if t > healed), default=None)
    edges = sorted(t for t in paid if t > broken - 2)
    gap = max((b - a for a, b in zip(edges, edges[1:])), default=0)
    print(f'  lunas {len(paid)} (saat gangguan {during}), pulih {first - healed:.1f} dtk setelah komponen kembali, '
          f'jeda terpanjang {gap:.1f} dtk, jawaban terlama {slowest[0]:.1f} dtk' if first else '  TIDAK PULIH')
    print('  kesalahan yang dilihat pembeli:', dict(errors) or '-')

    def sql(query):
        return docker('exec', container('postgres'), 'psql', '-U', 'finledger', '-d', 'finledger', '-tAc', query)

    # Saga dan poin menyusul lewat latar belakang.
    settled = time.time()
    while True:
        rows = [line.split('|') for line in sql(f"""
            select u.username,
                   (select count(*) from orders o where o.owner_id = u.username),
                   (select count(*) from orders o where o.owner_id = u.username and o.status = 'PAID'),
                   (select (opening_balance - balance)::bigint from accounts where owner_id = u.username and currency = 'IDR'),
                   (select (balance - opening_balance)::bigint from accounts where owner_id = u.username and currency = 'A_POIN')
              from app_users u where u.username like '{prefix}-%'""").splitlines()]
        running = int(sql("select count(*) from order_sagas where status = 'RUNNING'"))
        wrong = [r for r in rows if int(r[1]) != keys[r[0]] or int(r[2]) != int(r[1]) or int(r[3]) != PRICE * int(r[2])
                 or int(r[4]) != int(r[2])]
        if (not wrong and not running) or time.time() - settled > 150:
            break
        time.sleep(2)
    total = sum(int(r[2]) for r in rows)
    stock = api.must('POST', '/stock/reconciliation', None, admin, timeout=60)
    ledger = api.must('POST', '/reconciliation/runs', {}, admin, timeout=60)
    ok = first and not wrong and not running and not stuck and total == len(paid) and len(rows) == BUYERS \
        and stock['status'] == ledger['status'] == 'BALANCED'
    print(f"  {'LULUS' if ok else 'GAGAL'}: {total} pesanan lunas dan {sum(keys.values())} kunci cocok per akun, "
          f"saga tersisa {running}, stok {stock['status']}, ledger {ledger['status']}, "
          f'tuntas {time.time() - settled:.0f} dtk setelah beban berhenti')
    for row in wrong[:5]:
        print('   selisih (akun, pesanan, lunas, saldo terpakai, poin):', row, 'kunci', keys[row[0]])
    for item in stuck[:5]:
        print('   tidak pernah dijawab pasti:', item)
    return bool(ok)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--project', default='zlt')
    parser.add_argument('--url', default='http://127.0.0.1:18080')
    parser.add_argument('faults', nargs='*', metavar='gangguan', help=', '.join(FAULTS))
    options = parser.parse_args()
    unknown = set(options.faults) - set(FAULTS)
    if unknown:
        parser.error(f'tidak dikenal: {unknown}')
    password = os.environ.get('OWNER_ADMIN_PASSWORD') or sys.exit('OWNER_ADMIN_PASSWORD belum diisi')
    results = [run(fault, Api(options.url), lambda service: f'{options.project}-{service}-1', password)
               for fault in options.faults or FAULTS]
    sys.exit(0 if all(results) else 1)
