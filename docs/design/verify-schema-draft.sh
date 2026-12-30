#!/usr/bin/env bash
# Uji f1-f3-schema-draft.sql di cluster PostgreSQL sementara. Tidak menyentuh database lain.
# Butuh initdb, pg_ctl, psql, pgbench (PostgreSQL 16) di PATH.
# Pakai: ./verify-schema-draft.sh <folder-kerja-kosong> [port]
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="${1:?folder kerja wajib diisi}"; port="${2:-55439}"
[ -e "$work/data" ] && { echo "$work/data sudah ada"; exit 1; }
mkdir -p "$work"
export PGHOST=127.0.0.1 PGPORT="$port" PGUSER=uji PGDATABASE=postgres PGCLIENTENCODING=UTF8 PGOPTIONS="-c client_min_messages=warning"
initdb -D "$work/data" -U uji -A trust -E UTF8 --no-locale >"$work/initdb.log"
pg_ctl -D "$work/data" -o "-p $port -c listen_addresses=127.0.0.1 -c max_connections=120 -c deadlock_timeout=100ms" -l "$work/pg.log" -w start >/dev/null
trap 'pg_ctl -D "$work/data" -m fast stop >/dev/null' EXIT
q() { psql -X -q -v ON_ERROR_STOP=1 -At "$@"; }
bench() { pgbench -n "$@" >>"$work/bench.log" 2>&1; }

# 1. Skema sekarang + data contoh, lalu draft. sort -V: V10 harus setelah V9.
for f in $(ls "$here"/../../src/main/resources/db/migration/V*.sql | sort -V); do q -1 -f "$f"; done
q -c "INSERT INTO app_users (username, password_hash) VALUES ('merchant','x'),('customer','x');
      INSERT INTO app_user_roles SELECT id, CASE username WHEN 'merchant' THEN 'MERCHANT' ELSE 'CUSTOMER' END FROM app_users;
      INSERT INTO accounts (owner_id, account_name, account_type, currency, balance, opening_balance)
      VALUES ('pembeli','p','LIABILITY','IDR',100000000,100000000),('merch-001','m','REVENUE','IDR',0,0);
      INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload)
      VALUES ('JOURNAL_TRANSACTION','lama','POINTS_AWARDED','{}');"
q -1 -f "$here/f1-f3-schema-draft.sql"
q -f "$here/verify-schema-draft.sql"
q -c "SELECT t_check('V1-V11 lalu V12-V18 jalan di atas data lama', true)"
q -c "SELECT t_check('merchant menjadi FRANCHISE_OWNER di toko-001', count(*) = 1)
        FROM user_role_locations u JOIN app_users a ON a.id = u.user_id JOIN locations l ON l.id = u.location_id
       WHERE a.username = 'merchant' AND u.role = 'FRANCHISE_OWNER' AND l.code = 'toko-001'"
q -c "SELECT t_check('role MERCHANT habis', count(*) = 0) FROM app_user_roles WHERE role = 'MERCHANT'"

# 2. 1.000 percobaan, 50 koneksi, 100 stok.
loc=$(q -c "SELECT id FROM locations WHERE code = 'toko-001'")
q -c "INSERT INTO stock_balances (location_id, sku, on_hand) VALUES ('$loc','rebutan',100),('$loc','a',100000),('$loc','b',100000);
      INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after, source_type, source_id, source_line, actor)
      SELECT location_id, sku, 'INITIAL', on_hand, on_hand, 'SEED', 'uji', sku, 'uji' FROM stock_balances;"
echo "SELECT t_reserve('$loc', ARRAY['rebutan']);" >"$work/reserve.sql"
bench -c 50 -j 4 -t 20 -f "$work/reserve.sql"
q -c "SELECT t_check('rebutan stok', count(*) FILTER (WHERE kind='reserved') = 100 AND count(*) FILTER (WHERE kind='rejected') = 900,
        count(*) FILTER (WHERE kind='reserved') || ' berhasil, ' || count(*) FILTER (WHERE kind='rejected') || ' ditolak') FROM t_log"
q -c "SELECT t_check('pesanan yang ditolak tidak tertinggal', count(*) = 100) FROM orders"

# 3. Bayar melawan kedaluwarsa pada 100 pesanan yang sama.
q -c "UPDATE orders SET order_number = 'R-' || n FROM (SELECT id x, row_number() OVER () n FROM orders) s WHERE id = x"
printf '%s\n' '\set n random(1, 100)' "SELECT t_pay('R-' || :n);" >"$work/pay.sql"
printf '%s\n' '\set n random(1, 100)' "SELECT t_expire('R-' || :n);" >"$work/expire.sql"
bench -c 40 -j 4 -t 100 -f "$work/pay.sql" -f "$work/expire.sql"
q -c "SELECT t_check('bayar vs kedaluwarsa: satu pemenang per pesanan',
        count(*) = 100 AND count(DISTINCT ref) = 100 AND count(*) FILTER (WHERE kind='paid') BETWEEN 1 AND 99,
        count(*) FILTER (WHERE kind='paid') || ' lunas, ' || count(*) FILTER (WHERE kind='expired') || ' kedaluwarsa')
        FROM t_log WHERE kind IN ('paid','expired')"
q -c "SELECT t_check('uang masuk toko = pesanan lunas', (SELECT balance FROM accounts WHERE owner_id='merch-001')
        = (SELECT SUM(total) FROM orders WHERE status = 'PAID'))"

# 4. Dua barang per pesanan: urutan acak sebagai pembanding, lalu urutan tetap.
printf '%s\n' '\set r random(0, 1)' '\if :r' "SELECT t_reserve('$loc', ARRAY['a','b']);" '\else' \
    "SELECT t_reserve('$loc', ARRAY['b','a']);" '\endif' >"$work/unsorted.sql"
echo "SELECT t_reserve('$loc', ARRAY['a','b']);" >"$work/sorted.sql"
dead() { q -c "SELECT pg_stat_force_next_flush()" >/dev/null; grep -c 'deadlock detected' "$work/pg.log" || true; }
bench -c 10 -j 2 -t 5 -f "$work/unsorted.sql"; d1=$(dead)
bench -c 30 -j 4 -t 50 -f "$work/sorted.sql"; d2=$(dead)
q -c "SELECT t_check('urutan kunci tetap: 1500 pesanan tanpa deadlock', $d2 - $d1 = 0, 'pembanding tanpa urutan: $d1 deadlock')"

# 5. Serah terima, lalu rekonsiliasi.
q -c "SELECT t_fulfill(id) FROM orders WHERE status = 'PAID'" >/dev/null
q -c "SELECT t_check('rekonsiliasi stok tanpa selisih', (SELECT count(*) FROM t_stock_variance) = 0,
        (SELECT count(*) FROM stock_movements) || ' pergerakan')"

# 6. Delapan relay outbox sekaligus.
q -c "DELETE FROM outbox_events; INSERT INTO outbox_events (aggregate_type, aggregate_id, event_type, payload, topic, event_key)
      SELECT 'ORDER', 'o' || (g % 60), 'E', '{}', 't', 'o' || (g % 60) FROM generate_series(1, 600) g;"
echo "SELECT t_relay();" >"$work/relay.sql"
bench -c 8 -j 4 -t 200 -f "$work/relay.sql"
q -c "SELECT t_check('outbox: 600 event terkirim sekali', count(*) = 600 AND count(DISTINCT ref) = 600) FROM t_log WHERE kind LIKE 'sent:%'"
q -c "SELECT t_check('outbox: urutan per aggregate terjaga', count(*) = 0) FROM
        (SELECT ref::bigint s, lag(ref::bigint) OVER (PARTITION BY kind ORDER BY at) p FROM t_log WHERE kind LIKE 'sent:%') x WHERE p > s"

# 7. Aturan yang dijaga database.
q -c "SELECT t_rejects('stok minus', \$\$UPDATE stock_balances SET on_hand = -1 WHERE sku = 'a'\$\$);
      SELECT t_rejects('ubah pergerakan stok', \$\$UPDATE stock_movements SET quantity_delta = 1\$\$);
      SELECT t_rejects('sumber pergerakan ganda', \$\$INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after, source_type, source_id, source_line, actor)
          SELECT location_id, sku, 'SALE', -1, 0, source_type, source_id, source_line, 'uji' FROM stock_movements LIMIT 1\$\$);
      SELECT t_rejects('lunas tanpa jurnal', \$\$UPDATE orders SET status = 'PAID' WHERE status = 'PENDING_PAYMENT'\$\$);
      SELECT t_rejects('kunci idempotency ganda per pemilik', \$\$UPDATE orders SET owner_id = 'x', idempotency_key = 'x'\$\$);
      SELECT t_rejects('refund melebihi jumlah', \$\$UPDATE order_items SET refunded_quantity = quantity + 1\$\$);
      SELECT t_rejects('petugas tanpa role', \$\$INSERT INTO user_role_locations SELECT a.id, 'DC_STAFF', l.id FROM app_users a, locations l LIMIT 1\$\$);"

# 8. Rumus refund.
q -c "SELECT t_refund_property()"
