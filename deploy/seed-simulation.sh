#!/usr/bin/env bash
# F2.4: mengisi toko, pusat distribusi, produk, dan stok simulasi untuk melihat perilaku sistem pada skala besar.
# Pilihan sadar, tidak pernah dijalankan otomatis. Semua kodenya berawalan "sim-".
#
#   ./seed-simulation.sh                                  500 toko, 5 DC, 5.000 SKU, 1.000 SKU per toko (±320 MB)
#   STORES=50 SKUS=1000 PER_STORE=300 ./seed-simulation.sh   untuk VPS kecil
#
# PERHATIAN: riwayat stok hanya bisa ditambah, jadi data ini tidak bisa dihapus lewat aplikasi. Satu-satunya jalan
# kembali adalah restore backup. Karena itu skrip ini membuat backup lebih dulu.
cd "$(dirname "$0")"
. ./lib.sh
STORES="${STORES:-500}" SKUS="${SKUS:-5000}" PER_STORE="${PER_STORE:-1000}"
for n in "$STORES" "$SKUS" "$PER_STORE"; do [[ "$n" =~ ^[1-9][0-9]{0,4}$ ]] || die "jumlah tidak sah: $n"; done
[ "$STORES" -le 500 ] && [ "$SKUS" -le 5000 ] && [ "$PER_STORE" -le "$SKUS" ] \
  || die "paling banyak 500 toko dan 5000 SKU, dan PER_STORE tidak boleh melebihi SKUS"

db=$(container postgres)
redis=$(container redis)
sql() { docker exec -i "$db" psql -X -q -v ON_ERROR_STOP=1 -U "$DB_USER" -d "$DB_NAME" "$@"; }
[ "$(sql -At -c "SELECT count(*) FROM products WHERE sku LIKE 'sim-%'")" = 0 ] || die "data simulasi sudah ada"
[ "${ASSUME_YES:-}" = yes ] || { read -rp "Isi $STORES toko, 5 DC, $SKUS SKU ke project $PROJECT? Ketik ya: " a; [ "$a" = ya ] || die "dibatalkan"; }
./backup.sh

say "mengisi data simulasi"
sql -1 -v stores="$STORES" -v skus="$SKUS" -v per_store="$PER_STORE" < seed-simulation.sql
sql -c "VACUUM (ANALYZE) products, locations, stock_balances, stock_movements, accounts"
# Produk masuk tanpa lewat aplikasi, jadi cache katalog dikosongkan dari sini.
docker exec "$redis" redis-cli INCR finledger:catalog:generation > /dev/null
sql -c "SELECT (SELECT count(*) FROM locations WHERE type = 'STORE') AS toko,
               (SELECT count(*) FROM locations WHERE type = 'DC') AS dc,
               (SELECT count(*) FROM products) AS produk,
               (SELECT count(*) FROM stock_balances) AS saldo_stok,
               (SELECT count(*) FROM stock_movements) AS pergerakan,
               pg_size_pretty(pg_database_size(current_database())) AS ukuran_db"
say "selesai"
