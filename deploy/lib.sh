# Dipakai bersama backup.sh, verify-backup.sh, restore.sh, dan release.sh. Tidak dijalankan langsung.
set -euo pipefail
umask 077   # dump berisi hash password dan data pelanggan

PROJECT="${PROJECT:-zledger}"
BACKUP_DIR="${BACKUP_DIR:-/var/backups/zledger}"
DB_USER="${DB_USER:-finledger}"
DB_NAME="${DB_NAME:-finledger}"

say() { echo "$(date '+%F %T') $*"; }
die() { say "GAGAL: $*" >&2; exit 1; }

# Dicari lewat label compose, jadi tidak bergantung pada file override yang dipakai saat "up".
container() {
  local id
  id=$(docker ps -q --filter "label=com.docker.compose.project=$PROJECT" --filter "label=com.docker.compose.service=$1" | head -1)
  [ -n "$id" ] || die "container $1 di project $PROJECT tidak berjalan"
  echo "$id"
}

latest_backup() { ls -1 "$BACKUP_DIR"/zledger-*.dump 2>/dev/null | sort | tail -1; }

# Dua angka: akun yang saldonya beda dari ledger, dan jurnal yang tidak seimbang atau tidak punya pasangan entri.
# Aturannya sama dengan ReconciliationService.
RECONCILE_SQL="
SELECT (SELECT count(*) FROM accounts a WHERE a.balance <> a.opening_balance + COALESCE(
          (SELECT sum(CASE WHEN e.entry_type = 'CREDIT' THEN e.amount ELSE -e.amount END)
             FROM ledger_entries e WHERE e.account_id = a.id), 0)),
       (SELECT count(*) FROM (SELECT j.id FROM journal_transactions j LEFT JOIN ledger_entries e ON e.transaction_id = j.id
          GROUP BY j.id HAVING count(e.id) < 2
              OR sum(CASE WHEN e.entry_type = 'CREDIT' THEN e.amount ELSE -e.amount END) <> 0) x)"
