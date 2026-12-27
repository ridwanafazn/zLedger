#!/usr/bin/env bash
# Membuat akun demo untuk database yang baru (kosong): dompet pelanggan dan akun merchant.
# Aman dijalankan berulang: akun yang sudah ada dilewati.
#
# Pemakaian:
#   ADMIN_PASSWORD='...' ./seed-demo.sh https://api.contoh.my.id
#   ADMIN_PASSWORD='...' ./seed-demo.sh http://localhost:8080
#
# Opsional: OWNER_ID (default demo-customer), MERCHANT_ID (default merch-001),
#           ADMIN_USER (default admin), CURL_OPTS (mis. -k untuk sertifikat uji lokal).
set -euo pipefail
CURL_OPTS="${CURL_OPTS:-}"

BASE="${1:?Beri base URL, mis. https://api.contoh.my.id}"
BASE="${BASE%/}/api/v1"
ADMIN_USER="${ADMIN_USER:-admin}"
: "${ADMIN_PASSWORD:?Set ADMIN_PASSWORD}"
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
  -d "{\"username\":\"$ADMIN_USER\",\"password\":\"$ADMIN_PASSWORD\"}" | json_get accessToken)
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
echo "Selesai."
