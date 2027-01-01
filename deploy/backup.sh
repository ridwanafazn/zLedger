#!/usr/bin/env bash
# Backup database dan berkas bukti bayar. Aman dijalankan saat aplikasi melayani request.
#
#   ./backup.sh              jadwalkan lewat cron, lihat README
#
# Opsional: BACKUP_DIR (default /var/backups/zledger), KEEP_DAYS (default 14), PROJECT (default zledger),
#           BACKUP_REMOTE (tujuan rclone, mis. "r2:zledger-backup") untuk salinan di luar VPS.
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"
KEEP_DAYS="${KEEP_DAYS:-14}"

mkdir -p "$BACKUP_DIR"
exec 9>"$BACKUP_DIR/.lock"
if command -v flock >/dev/null; then flock -n 9 || die "backup lain masih berjalan"; fi

pg=$(container postgres)
name="zledger-$(date +%Y%m%d-%H%M%S)"
tmp="$BACKUP_DIR/.$name.tmp"
trap 'rm -f "$tmp" "$tmp.tar"' EXIT

docker exec "$pg" pg_dump -U "$DB_USER" -d "$DB_NAME" -Fc >"$tmp"
# pg_dump yang terputus bisa meninggalkan file yang tampak wajar. Bukan grep -q: ia menutup pipa lebih awal, dan
# dengan pipefail dump yang utuh sesekali dianggap gagal.
docker exec -i "$pg" pg_restore --list <"$tmp" | grep 'TABLE DATA public ledger_entries' >/dev/null || die "isi dump tidak lengkap"

app=$(docker ps -q --filter "label=com.docker.compose.project=$PROJECT" --filter "label=com.docker.compose.service=app" | head -1)
if [ -n "$app" ]; then
  docker exec "$app" tar -C /app/data -cf - blob-store >"$tmp.tar"
  mv "$tmp.tar" "$BACKUP_DIR/$name.blobs.tar"
else
  say "container app tidak berjalan: berkas bukti bayar tidak ikut"
fi

mv "$tmp" "$BACKUP_DIR/$name.dump"
(cd "$BACKUP_DIR" && sha256sum "$name".* >"$name.sha256")

if [ -n "${BACKUP_REMOTE:-}" ]; then
  rclone copy "$BACKUP_DIR" "$BACKUP_REMOTE" --include "$name.*"
fi

# Dihapus hanya setelah backup baru jadi, dan yang terakhir selalu tersisa.
find "$BACKUP_DIR" -maxdepth 1 -name 'zledger-*' -mtime "+$KEEP_DAYS" ! -name "$name.*" -delete
say "backup $BACKUP_DIR/$name.dump ($(du -h "$BACKUP_DIR/$name.dump" | cut -f1))"
