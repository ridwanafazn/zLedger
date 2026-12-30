#!/usr/bin/env bash
# Mengisi server lokal (compose.local.yaml): akun untuk tiap role, satu pusat distribusi, voucher contoh, dan rantai
# pasok yang sedang berjalan (barang di gudang, truk di jalan, usulan isi ulang, tabung). Aman dijalankan berulang. Password semua akun petugas: rahasia123.
set -euo pipefail
BASE="${1:-http://localhost:8080}"
case "$BASE" in http://localhost:*|http://127.0.0.1:*) ;; *) echo "Hanya untuk server lokal" >&2; exit 1 ;; esac

for _ in $(seq 60); do curl -fsS -o /dev/null "$BASE/v3/api-docs" 2>/dev/null && break; sleep 2; done
TOKEN=$(curl -fsS "$BASE/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123"}' | sed -nE 's/.*"accessToken":"([^"]+)".*/\1/p')

api() { # method path [body]
  curl -sS -X "$1" "$BASE/api/v1$2" -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
    -H "X-Idempotency-Key: ${KEY:-seed-$RANDOM$RANDOM$RANDOM}" ${3:+-d "$3"}
}
location() { # kode
  api GET "/locations/search?q=$1" | sed 's/{"id"/\n{"id"/g' | grep "\"code\":\"$1\"" | sed -nE 's/^\{"id":"([^"]+)".*/\1/p' | head -1
}
id() { sed -nE 's/^\{"id":"([^"]+)".*/\1/p'; }
user() { # username role lokasi
  local places=""; [ -z "${3:-}" ] || places=",\"locations\":{\"$2\":[\"$3\"]}"
  api POST /users "{\"username\":\"$1\",\"password\":\"rahasia123\",\"roles\":[\"$2\"]$places}" >/dev/null
  echo "akun : $1 ($2)"
}

api POST /locations '{"code":"dc-subang","type":"DC","name":"DC Subang","city":"Subang"}' >/dev/null
DC=$(location dc-subang) STORE=$(location toko-001)
user kasir STORE_STAFF "$STORE"
user gudang DC_STAFF "$DC"
user pengadaan PROCUREMENT
user juragan FRANCHISE_OWNER "$STORE"
ADMIN_USER=admin OWNER_ADMIN_PASSWORD=admin123 bash "$(dirname "$0")/seed-demo.sh" "$BASE"

# Dari sini hanya sekali: supplier contoh menandakan sisanya sudah ada.
if api GET /suppliers | grep -q '"code":"sumber-pangan"'; then echo "rantai pasok: sudah ada"; exit 0; fi
SUPPLIER=$(api POST /suppliers '{"code":"sumber-pangan","name":"CV Sumber Pangan","contact":"Bagian penjualan","leadTimeDays":3}' | id)
day() { date -d "+$1 day" +%F; }

order() { # barang
  api POST /purchase-orders "{\"supplierId\":\"$SUPPLIER\",\"dcId\":\"$DC\",\"expectedOn\":\"$(day 3)\",\"items\":[$1]}" | id
}
item() { echo "{\"sku\":\"$1\",\"quantity\":$2,\"unitCost\":$3}"; }
lot() { echo "{\"sku\":\"$1\",\"lotCode\":\"$2\",\"expiresOn\":\"$(day "$3")\",\"accepted\":$4,\"rejected\":0}"; }
line() { echo "{\"sku\":\"$1\",\"quantity\":$2}"; }

PO=$(order "$(item indomie-goreng-5 400 12500),$(item susu-ultra-1l 200 17000),$(item beras-pandan-5kg 150 64000)")
api POST "/purchase-orders/$PO/place" >/dev/null
api POST "/purchase-orders/$PO/receipts" "{\"deliveryNote\":\"SJ-001\",\"lines\":[$(lot indomie-goreng-5 IG-2401 20 150),$(lot indomie-goreng-5 IG-2402 180 250),$(lot susu-ultra-1l SU-118 25 200),$(lot beras-pandan-5kg BR-07 300 100)]}" >/dev/null
PO=$(order "$(item telur-ayam-1kg 120 26000),$(item minyak-goreng-2l 100 33000)")
api POST "/purchase-orders/$PO/place" >/dev/null
echo "pembelian: satu diterima sebagian, satu menunggu datang"

transfer() { api POST /stock-transfers "{\"fromId\":\"$DC\",\"toId\":\"$STORE\",\"items\":[$1]}" | id; }
ON_ROAD=$(transfer "$(line indomie-goreng-5 60),$(line susu-ultra-1l 40)")
api POST "/stock-transfers/$ON_ROAD/dispatch" "{\"items\":[$(line indomie-goreng-5 60),$(line susu-ultra-1l 40)]}" >/dev/null
transfer "$(line beras-pandan-5kg 30)" >/dev/null
echo "pengiriman: satu di jalan, satu menunggu dikirim gudang"

api PUT /replenishment/rules "{\"locationId\":\"$STORE\",\"sku\":\"beras-pandan-5kg\",\"min\":180,\"target\":240,\"sourceDcId\":\"$DC\"}" >/dev/null
api PUT /replenishment/rules "{\"locationId\":\"$DC\",\"sku\":\"kopi-kapal-api\",\"min\":50,\"target\":300,\"supplierId\":\"$SUPPLIER\"}" >/dev/null
echo "isi ulang: dua usulan"

serials() { seq -f "\"$1-%03g\"" 1 "$2" | paste -sd, -; }
api POST /assets "{\"locationId\":\"$STORE\",\"kind\":\"LPG_3KG\",\"filled\":true,\"serials\":[$(serials LPG3 12)]}" >/dev/null
api POST /assets "{\"locationId\":\"$STORE\",\"kind\":\"GALON_19L\",\"filled\":true,\"serials\":[$(serials GLN 8)]}" >/dev/null
echo "tabung: LPG3-001 sampai LPG3-012, GLN-001 sampai GLN-008"
api POST /franchise/agreements "{\"locationId\":\"$STORE\",\"royaltyPercent\":5,\"startsOn\":\"$(day 0)\",\"note\":\"Perjanjian contoh\"}" >/dev/null
echo "waralaba: royalti 5% untuk toko-001 mulai hari ini"
