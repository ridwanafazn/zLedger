#!/usr/bin/env bash
# MENGGANTI database aplikasi dengan isi backup. Database lama dibackup dulu.
#
#   ./restore.sh <file.dump>
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"
here="$(cd "$(dirname "$0")" && pwd)"

dump="${1:?file .dump wajib diisi}"
[ -f "$dump" ] || die "$dump tidak ada"
pg=$(container postgres)

"$here/verify-backup.sh" "$dump"
if [ "${ASSUME_YES:-}" != "yes" ]; then
  read -r -p "Semua data setelah backup ini hilang. Ketik nama project ($PROJECT) untuk lanjut: " answer
  [ "$answer" = "$PROJECT" ] || die "dibatalkan"
fi

app=$(docker ps -q --filter "label=com.docker.compose.project=$PROJECT" --filter "label=com.docker.compose.service=app" | head -1)
# KEEP_DAYS besar: rotasi tidak boleh menghapus file yang sedang dipulihkan.
KEEP_DAYS=36500 "$here/backup.sh"
[ -z "$app" ] || docker stop -t 30 "$app" >/dev/null

# Skema dikosongkan dulu agar tabel dari migrasi yang lebih baru tidak tertinggal. Semuanya satu transaksi:
# COMMIT hanya dikirim bila dump terbaca sampai habis, jadi kegagalan membiarkan database lama utuh.
{
  echo 'SET client_min_messages = warning; BEGIN; DROP SCHEMA public CASCADE; CREATE SCHEMA public;'
  docker exec -i "$pg" pg_restore --no-owner -f - <"$dump" && echo 'COMMIT;'
} | docker exec -i "$pg" psql -X -q -v ON_ERROR_STOP=1 -U "$DB_USER" -d "$DB_NAME" >/dev/null || failed=1

blobs="${dump%.dump}.blobs.tar"
[ -z "$app" ] || docker start "$app" >/dev/null
[ -z "${failed:-}" ] || die "restore dibatalkan, database lama tidak berubah"
if [ -n "$app" ] && [ -f "$blobs" ]; then docker exec -i "$app" tar -C /app/data -xf - <"$blobs"; fi
say "database dipulihkan dari $(basename "$dump")"
