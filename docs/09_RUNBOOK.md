# Runbook

Yang dilakukan saat Kiosq bermasalah. Berlaku untuk mode satu proses di VPS (`deploy/compose.yaml`) mulai F5. Pemasangan versi baru,
backup, dan rollback ada di [`deploy/README.md`](../deploy/README.md).

Semua perintah dijalankan di VPS dari folder ini:

```bash
cd /opt/zledger/deploy
```

## Lima menit pertama

```bash
docker compose ps                       # semua harus "healthy"; caddy cukup "Up"
docker compose logs --since 15m app | grep -E " (ERROR|WARN) " | tail -30
docker compose exec -T app wget -qO- localhost:8081/actuator/health
df -h / && free -h                      # disk dan memori
docker stats --no-stream
```

Cocokkan dengan gejalanya:

| Gejala | Kemungkinan | Bagian |
|---|---|---|
| Situs tidak terhubung atau `502` | Aplikasi atau Caddy mati | [Aplikasi mati](#aplikasi-mati) |
| `503`, "Layanan sedang tidak tersedia" | PostgreSQL mati; bila hanya login yang gagal, Redis | [PostgreSQL](#postgresql-mati-atau-macet), [Redis](#redis-mati-atau-kosong) |
| Semua permintaan menggantung | PostgreSQL macet | [PostgreSQL](#postgresql-mati-atau-macet) |
| Semua permintaan lambat ±2 detik | Redis mati | [Redis](#redis-mati-atau-kosong) |
| Belanja jalan, poin tidak masuk | Kafka mati, atau pesannya gagal diproses | [Kafka](#poin-tidak-masuk) |
| Pesanan terus "sedang diproses" | Langkah saga belum selesai | [Pesanan tertahan](#pesanan-tertahan) |
| Rekonsiliasi menemukan selisih | Cacat, atau data diubah dari luar aplikasi | [Selisih](#rekonsiliasi-menemukan-selisih) |
| Semua komponen gagal menulis | Disk penuh | [Disk penuh](#disk-penuh) |

Jangan mengubah saldo, stok, atau status saga langsung di database. Jurnal dan pergerakan stok tidak bisa diubah, jadi perubahan
langsung akan muncul sebagai selisih.

## Aplikasi mati

Docker menyalakannya lagi sendiri, dan pembeli bisa berbelanja ±15 detik kemudian. Pembayaran yang terputus dilanjutkan
sendiri; pembeli yang mencoba lagi tidak tertagih dua kali.

Bila terus mati:

```bash
docker compose logs --tail 100 app
docker inspect -f '{{.State.OOMKilled}} {{.State.ExitCode}} {{.RestartCount}}' "$(docker compose ps -aq app)"
```

- `true` atau kode 137: container melewati batas 1 GB. Kode 3: heap habis. Simpan log-nya sebelum menyalakan ulang.
- Gagal sejak rilis terakhir: baca batas rollback di `deploy/README.md`, lalu pasang versi sebelumnya. Pakai id-nya, bukan nama
  `:previous`, karena `release.sh` memindahkan nama itu lebih dulu:

```bash
SKIP_PULL=yes ./release.sh "$(docker image inspect -f '{{.Id}}' zledger-engine:previous)"
```

## PostgreSQL mati atau macet

```bash
docker compose logs --tail 50 postgres
docker compose restart postgres
```

Aplikasi tersambung lagi sendiri dalam 6 sampai 10 detik, tanpa restart.

Bila macet tetapi masih bisa dimasuki, cari yang menahannya:

```bash
docker compose exec -T postgres psql -U finledger -d finledger -c "
SELECT pid, state, now() - xact_start AS lama, pg_blocking_pids(pid) AS ditahan, left(query, 80) AS kueri
  FROM pg_stat_activity WHERE datname = 'finledger' AND xact_start IS NOT NULL ORDER BY xact_start LIMIT 10"
```

Hentikan hanya transaksi yang menahan yang lain: `SELECT pg_terminate_backend(<pid>)`. Transaksinya dibatalkan utuh.

## Redis mati atau kosong

```bash
docker compose logs --tail 50 redis
docker compose restart redis
```

Selama Redis mati, belanja tetap jalan tetapi lambat, dan login serta perpanjangan sesi dijawab `503`. Pembayaran ganda tetap
dicegah oleh jurnal di PostgreSQL. Bila isinya hilang, semua orang perlu masuk lagi setelah tokennya habis.

**Token yang sudah dicabut diterima lagi** selama Redis mati, atau sesudah isinya hilang, paling lama 60 menit. Bila ada akun yang baru saja
dinonaktifkan karena disalahgunakan, jangan menunggu. Ganti `JWT_SECRET` di `.env`, lalu:

```bash
docker compose up -d --no-build --no-deps app
```

Semua token yang beredar langsung ditolak. Pengguna yang sesinya masih ada di Redis mendapat token baru tanpa masuk ulang, sedangkan
akun nonaktif ditolak.

## Poin tidak masuk

```bash
docker compose ps kafka
docker compose exec -T postgres psql -U finledger -d finledger -c "
SELECT status, count(*), min(created_at) AS tertua FROM outbox_events GROUP BY status"
```

- **`PENDING` atau `FAILED` menumpuk:** Kafka tidak menerima. Jalankan `docker compose restart kafka`. Sisanya terkirim sendiri; yang `FAILED`
  dicoba lagi tiap 5 menit.
- **Semua `PUBLISHED`:** pesannya sampai tetapi gagal diproses. Lihat antreannya dengan akun admin milik Anda:

```bash
API=https://<DOMAIN>/api/v1
read -rsp 'Password owner-admin: ' PASS; echo
TOKEN=$(curl -s "$API/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"owner-admin\",\"password\":\"$PASS\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
curl -s "$API/admin/dead-letters" -H "Authorization: Bearer $TOKEN"
```

Sebabnya tercatat di pesannya, pada `kafka_dlt-exception-message`:

```bash
docker compose exec -T kafka kafka-console-consumer --bootstrap-server localhost:9092 \
  --topic <topik>.dlt --from-beginning --timeout-ms 5000 --property print.headers=true
```

Perbaiki, lalu kirim ulang. Aman diulang karena pesan yang sudah diproses diabaikan:

```bash
curl -s -X POST "$API/admin/dead-letters/replay?topic=<topik>" -H "Authorization: Bearer $TOKEN"
```

## Pesanan tertahan

```bash
docker compose exec -T postgres psql -U finledger -d finledger -c "
SELECT order_id, kind, attempts, next_attempt_at, last_error
  FROM order_sagas WHERE status = 'RUNNING' ORDER BY created_at"
```

Baris yang muncul sebentar itu wajar. Yang tertahan dicoba lagi sendiri, mula-mula tiap 30 detik lalu makin jarang sampai 16 menit.
`last_error` menyebut apa yang ditunggu. Hidupkan komponennya dan tunggu `next_attempt_at`.

Jangan menghapus barisnya: uang atau stok di tengah jalan tidak akan pernah dibereskan. Bila sebabnya cacat di kode, pasang
perbaikannya; saga melanjutkan dari langkah terakhir.

## Rekonsiliasi menemukan selisih

Rekonsiliasi tidak berjalan terjadwal. Jalankan dari `/proof` tab Integritas, atau dengan `TOKEN` dari bagian sebelumnya:

```bash
curl -s -X POST "$API/reconciliation/runs" -H "Authorization: Bearer $TOKEN"
curl -s -X POST "$API/stock/reconciliation" -H "Authorization: Bearer $TOKEN"
```

1. Simpan keadaannya lebih dulu: `./backup.sh`.
2. Selisih stok per batch setelah rollback dari F4 ke F3 sudah dikenal; lihat `deploy/README.md`.
3. Pulihkan backup sebelumnya ke database sementara dengan `./verify-backup.sh <file>`. Skrip itu memeriksa selisih ledger, jadi
   backup terakhir yang lolos menunjukkan sejak kapan selisihnya ada.
4. Betulkan saldo dengan jurnal balik dan stok dengan opname. Jangan dengan `UPDATE`.

## Disk penuh

Belum pernah diuji pada aplikasi ini. Lihat dulu apa yang memakan tempat:

```bash
docker system df
du -sh /var/backups/zledger
docker ps -q | xargs docker inspect -f '{{.LogPath}} {{.Name}}' | while read -r f n; do du -h "$f" | sed "s|$| $n|"; done
```

- Log aplikasi dibatasi 100 MB; log container lain tidak. Kosongkan yang besar dengan `truncate -s 0 <file>`.
- `docker image prune` membuang image tanpa nama; `zledger-engine:prod` dan `:previous` tidak ikut.
- Backup lama boleh dihapus setelah `./verify-backup.sh` lolos untuk yang terbaru.

Jangan pernah menjalankan `docker volume prune` atau `docker compose down -v`: database ada di volume.

Setelah ada ruang, nyalakan ulang yang berhenti dengan `docker compose restart postgres redis kafka app`, lalu jalankan rekonsiliasi.

## Server hilang

Perlu salinan backup di luar VPS (`BACKUP_REMOTE`). Tanpa itu datanya tidak bisa kembali.

1. Siapkan VPS baru sesuai `deploy/README.md` bagian 1 sampai 4.
2. Salin file backup ke `/var/backups/zledger`, lalu jalankan `./restore.sh <file>`.
3. Arahkan domain, lalu jalankan kedua rekonsiliasi.

Transaksi setelah backup terakhir hilang. Dengan jadwal harian, itu paling banyak satu hari.

## Setelah pulih

1. Jalankan kedua rekonsiliasi; keduanya harus `BALANCED`.
2. Tidak ada saga `RUNNING` yang lebih tua dari beberapa menit, dan outbox tidak menumpuk.
3. Catat waktu mulai, waktu pulih, sebab, dan pencegahannya di `docs/07_PROGRESS_LOG.md`.

Gangguan di atas, selain disk penuh dan server hilang, bisa dilatih di laptop dengan `loadtest/chaos.py`. Hasilnya ada di
[Skenario 15](05_LOAD_TEST_PROOFS.md).
