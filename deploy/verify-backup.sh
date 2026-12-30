#!/usr/bin/env bash
# Memulihkan backup ke PostgreSQL sementara lalu memeriksa isinya. Tidak menyentuh database aplikasi.
#
#   ./verify-backup.sh [file.dump]     default: backup terbaru
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"

dump="${1:-$(latest_backup)}"
[ -n "$dump" ] && [ -f "$dump" ] || die "backup tidak ditemukan"
sum="${dump%.dump}.sha256"
if [ -f "$sum" ]; then (cd "$(dirname "$dump")" && sha256sum --quiet -c "$(basename "$sum")") || die "checksum tidak cocok"; fi

box="zledger-verify-$$"
trap 'docker rm -f "$box" >/dev/null 2>&1 || true' EXIT
docker run -d --name "$box" --network none --memory 256m -e POSTGRES_HOST_AUTH_METHOD=trust \
  -e POSTGRES_USER="$DB_USER" -e POSTGRES_DB="$DB_NAME" postgres:16-alpine >/dev/null
q() { docker exec -i "$box" psql -X -v ON_ERROR_STOP=1 -At -F ' ' -U "$DB_USER" -d "$DB_NAME" "$@"; }

# Image postgres menyala dua kali saat inisialisasi; TCP baru aktif pada yang kedua.
for _ in $(seq 60); do docker exec "$box" pg_isready -q -h 127.0.0.1 -U "$DB_USER" && break; sleep 1; done
docker exec -i "$box" pg_restore --exit-on-error --no-owner -U "$DB_USER" -d "$DB_NAME" <"$dump" || die "restore"

version=$(q -c "SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank DESC LIMIT 1")
read -r accounts journals users <<<"$(q -c "SELECT (SELECT count(*) FROM accounts), (SELECT count(*) FROM journal_transactions), (SELECT count(*) FROM app_users)")"
read -r variance unbalanced <<<"$(q -c "$RECONCILE_SQL")"
[ "$users" -gt 0 ] || die "tidak ada pengguna di dalam backup"
[ "$variance" = 0 ] && [ "$unbalanced" = 0 ] || die "$variance akun selisih, $unbalanced jurnal tidak seimbang"
say "restore teruji: $(basename "$dump"), skema V$version, $accounts akun, $journals jurnal, $users pengguna, selisih 0"
