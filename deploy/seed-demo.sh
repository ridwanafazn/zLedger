#!/usr/bin/env bash
# Mengisi database yang baru (kosong): dompet pelanggan, akun merchant, dan voucher contoh.
# Aman dijalankan berulang: yang sudah ada dilewati, dan voucher yang dinonaktifkan admin tetap nonaktif.
#
# Pemakaian:
#   OWNER_ADMIN_PASSWORD='...' ./seed-demo.sh https://api.contoh.my.id
#   OWNER_ADMIN_PASSWORD='...' ./seed-demo.sh http://localhost:8080
#
# Opsional: OWNER_ID (default demo-customer), MERCHANT_ID (default merch-001),
#           ADMIN_USER (default owner-admin), CURL_OPTS (mis. -k untuk sertifikat uji lokal).
set -euo pipefail
CURL_OPTS="${CURL_OPTS:-}"

BASE="${1:?Beri base URL, mis. https://api.contoh.my.id}"
BASE="${BASE%/}/api/v1"
# Bukan akun "admin": akun demo itu hanya bisa melihat.
ADMIN_USER="${ADMIN_USER:-owner-admin}"
: "${OWNER_ADMIN_PASSWORD:?Set OWNER_ADMIN_PASSWORD}"
OWNER_ID="${OWNER_ID:-demo-customer}"
MERCHANT_ID="${MERCHANT_ID:-merch-001}"

json_get() { sed -nE "s/.*\"$1\":\"?([^\",}]+)\"?.*/\1/p" | head -1; }
new_key() {
  # UUID v4: /proc (Linux) -> uuidgen -> acak dari /dev/urandom (Git Bash/macOS).
  cat /proc/sys/kernel/random/uuid 2>/dev/null && return
  uuidgen 2>/dev/null && return
  od -An -N16 -tx1 /dev/urandom | tr -d ' \n' | sed -E 's/^(.{8})(.{4}).(.{3}).(.{3})(.{12})$/\1-\2-4\3-a\4-\5/'
  echo
}

TOKEN=$(curl -fsS $CURL_OPTS -m 120 -X POST "$BASE/auth/login" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$OWNER_ADMIN_PASSWORD\"}" | json_get accessToken)
[ -n "$TOKEN" ] || { echo "Login admin gagal" >&2; exit 1; }

ensure_account() { # owner  name  type  currency  initialBalance
  local owner="$1" name="$2" type="$3" currency="$4" balance="$5" count
  count=$(curl -fsS $CURL_OPTS -m 60 -G "$BASE/ledger/accounts" \
    -H "Authorization: Bearer $TOKEN" \
    --data-urlencode "ownerId=$owner" --data-urlencode "currency=$currency" --data-urlencode "size=1" \
    | json_get totalElements)
  if [ "${count:-0}" != "0" ]; then
    echo "lewati : $owner $currency (sudah ada)"
    return
  fi
  curl -fsS $CURL_OPTS -m 60 -o /dev/null -X POST "$BASE/ledger/accounts" \
    -H "Authorization: Bearer $TOKEN" \
    -H "X-Idempotency-Key: $(new_key)" \
    -H 'Content-Type: application/json' \
    -d "{\"ownerId\":\"$owner\",\"accountName\":\"$name\",\"accountType\":\"$type\",\"currency\":\"$currency\",\"initialBalance\":$balance}"
  echo "dibuat : $owner $currency ($type, saldo awal $balance)"
}

ensure_account "$OWNER_ID"    "Dompet zLedger - IDR"    LIABILITY IDR    500000
ensure_account "$OWNER_ID"    "Dompet zLedger - A-Poin" LIABILITY A_POIN 5000
# Dompet untuk login demo non-admin: pemilik dompet harus sama dengan username.
for user in customer merchant; do
  ensure_account "$user" "Dompet $user - IDR"    LIABILITY IDR    500000
  ensure_account "$user" "Dompet $user - A-Poin" LIABILITY A_POIN 5000
done
ensure_account "$MERCHANT_ID" "Merchant zLedger - IDR"    REVENUE IDR    0
ensure_account "$MERCHANT_ID" "Merchant zLedger - A-Poin" REVENUE A_POIN 0

api() { # method  path  [curl args...]
  local method="$1" path="$2"; shift 2
  curl -sS $CURL_OPTS -m 60 -X "$method" "$BASE$path" -H "Authorization: Bearer $TOKEN" \
    -H 'Content-Type: application/json' "$@"
}

ensure_voucher() { # code  name  points  quota  description  [discount  minSpend]
  local code="$1" name="$2" points="$3" quota="$4" description="$5" discount="${6:-0}" min_spend="${7:-0}" body id
  local year; year=$(date -u +%Y)
  body=$(api POST /vouchers -d "{\"code\":\"$code\",\"name\":\"$name\",\"description\":\"$description\",\"pointsCost\":$points,\"totalQuota\":$quota,\"discountAmount\":$discount,\"minSpend\":$min_spend,\"startsAt\":\"$(date -u +%Y-%m-%d)T00:00:00\",\"endsAt\":\"$((year + 1))-12-31T23:59:59\"}")
  case "$body" in
    *"sudah ada"*)
      # Masih DRAFT berarti skrip sebelumnya terputus sebelum mengaktifkannya.
      body=$(api GET "/vouchers?status=DRAFT&size=100" | sed 's/{"id"/\n{"id"/g' | grep "\"code\":\"$code\"" || true)
      if [ -z "$body" ]; then echo "lewati : voucher $code (sudah ada)"; return; fi ;;
    *"\"code\":\"$code\""*) ;;
    *) echo "Voucher $code gagal dibuat: $body" >&2; exit 1 ;;
  esac
  id=$(printf '%s' "$body" | sed -nE 's/.*"id":"([0-9a-f-]{36})".*/\1/p' | head -1)
  api PATCH "/vouchers/$id/status" -f -o /dev/null -d '{"status":"ACTIVE"}'
  echo "dibuat : voucher $code ($points poin, kuota $quota)"
}

# Potongan belanja: dipilih di keranjang saat membayar.
ensure_voucher HEMAT-10RB "Potongan Rp10.000"  1000 500 "Untuk sekali belanja di toko mana pun." 10000 50000
# Hadiah barang: kodenya ditunjukkan di kasir.
ensure_voucher KOPI-SUSU  "Kopi susu dingin"   500  100 "Satu gelas di kedai kopi toko. Tunjukkan kodenya di kasir."
ensure_voucher TAS-KAIN   "Tas belanja kain"   1500 50  "Satu tas kain, muat belanjaan mingguan. Tunjukkan kodenya di kasir."
ensure_voucher TELUR-10   "Telur ayam 10 butir" 2500 25 "Satu kemasan isi 10. Tunjukkan kodenya di kasir."
echo "Selesai."
