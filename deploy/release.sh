#!/usr/bin/env bash
# Memasang versi aplikasi yang baru. Kembali ke versi sebelumnya bila yang baru tidak sehat.
#
#   ./release.sh ghcr.io/ridwanafazn/zledger:<sha>
#
# Urutan: backup + uji restore, tarik image, ganti container app, tunggu sehat.
# Database tidak ikut dikembalikan: versi sebelumnya berjalan di atas skema baru. Batasannya ada di README.
#
# Opsional: HEALTH_TIMEOUT detik (default 180), PROJECT (default zledger), SKIP_PULL=yes untuk image lokal.
# VPS dengan proxy bersama: isi COMPOSE_FILE=compose.yaml:compose.shared-proxy.yaml di deploy/.env.
. "$(cd "$(dirname "$0")" && pwd)/lib.sh"
cd "$(dirname "$0")"

image="${1:?beri nama image, mis. ghcr.io/ridwanafazn/zledger:<sha>}"
HEALTH_TIMEOUT="${HEALTH_TIMEOUT:-180}"
CURRENT=zledger-engine:prod        # nama yang dipakai compose.yaml
PREVIOUS=zledger-engine:previous

mkdir -p "$BACKUP_DIR"
exec 8>"$BACKUP_DIR/.release.lock"
if command -v flock >/dev/null; then flock -n 8 || die "rilis lain masih berjalan"; fi

compose() { docker compose -p "$PROJECT" ${ENV_FILE:+--env-file "$ENV_FILE"} "$@"; }

start_app() { compose up -d --no-build --no-deps --force-recreate app; }

healthy() {
  local id status end=$((SECONDS + HEALTH_TIMEOUT))
  while [ $SECONDS -lt $end ]; do
    id=$(docker ps -aq --filter "label=com.docker.compose.project=$PROJECT" --filter "label=com.docker.compose.service=app" | head -1)
    status=$(docker inspect -f '{{.State.Health.Status}}' "$id" 2>/dev/null || true)
    [ "$status" = healthy ] && return 0
    sleep 3
  done
  return 1
}

# Diperiksa sebelum menyentuh apa pun: .env yang kurang isi harus gagal di sini.
compose config -q || die "konfigurasi compose tidak lengkap"
# Tanpa file override, container baru lepas dari jaringan proxy: tetap "sehat", tetapi situsnya mati.
networks() { tr ' ' '\n' | grep -v '^$' | sort; }
lost=$(comm -23 <(docker inspect -f '{{range $n, $_ := .NetworkSettings.Networks}}{{$n}} {{end}}' "$(container app)" | networks) \
  <(compose config --format json | grep -oE '"name": "[^"]+"' | cut -d'"' -f4 | sort -u))
[ -z "$lost" ] || die "aplikasi akan terputus dari jaringan $lost; isi COMPOSE_FILE di .env (lihat README)"
old=$(docker inspect -f '{{.Image}}' "$(container app)")

./backup.sh
./verify-backup.sh
[ "${SKIP_PULL:-}" = yes ] || docker pull -q "$image"

docker tag "$old" "$PREVIOUS"
docker tag "$image" "$CURRENT"
if start_app && healthy; then
  say "rilis $image sehat"
  exit 0
fi

say "versi baru tidak sehat dalam $HEALTH_TIMEOUT detik, kembali ke versi sebelumnya"
compose logs --tail 60 app >&2 || true
docker tag "$PREVIOUS" "$CURRENT"
start_app && healthy || die "versi sebelumnya juga tidak sehat, periksa: docker compose logs app"
die "$image dibatalkan, versi sebelumnya sudah berjalan lagi. Baca \"Setelah rollback\" di README."
