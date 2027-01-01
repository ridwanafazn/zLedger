# Rilis F1–F6 ke VPS

Daftar sekali pakai untuk memindahkan situs publik dari versi `main` lama (skema V11) ke F6 (V21). Belum dijalankan di VPS.
Urutannya: **backend, Caddy, baru frontend**. Situs putus kira-kira satu menit di langkah 3, dan data harian tidak hilang.

Latihan di laptop, 1 Januari 2027, dengan `compose.yaml` dan `release.sh` yang sama: naik dari `main`, belanja, mundur ke `main`, lalu
naik lagi. Saldo, poin, dan stok cocok di setiap langkah. Yang belum bisa dilatih: proxy bersama, mengambil image dari GitHub, dan Vercel.

## 1. Sebelum hari rilis

- [ ] CI kedua PR hijau.
- [ ] Bisa masuk ke VPS lewat SSH, dan ke proyek `finledger-pos` di Vercel.
- [ ] Baca keadaan VPS sekarang. Semua perintah ini hanya membaca:

```bash
cd /opt/zledger && git status -sb && git log --oneline -1
docker compose ls
docker ps --format 'table {{.Names}}\t{{.Image}}\t{{.Status}}'
free -h && df -h /
```

| Periksa | Yang diharapkan | Bila tidak |
|---|---|---|
| `git status` | Branch `main`, tidak ada file berubah | Simpan perubahannya dulu (`git diff > ~/vps-lokal.patch`); jangan dibuang |
| Nama project | `zledger` | Tambahkan `PROJECT=<nama>` di depan setiap skrip |
| `available` di `free -h` | 1 GB atau lebih | Uji restore butuh ±256 MB sementara; jangan lanjut bila kurang dari 500 MB |
| Ruang `/` | 5 GB kosong atau lebih | Lihat "Disk penuh" di `docs/09_RUNBOOK.md` |

## 2. Merge PR backend

- [ ] Merge [PR backend](https://github.com/ridwanafazn/zLedger/pull/1) dengan **Create a merge commit**. VPS belum berubah.
- [ ] Tunggu job **Build, scan and publish image** di `main` hijau. Ini pertama kalinya job itu berjalan. Pemindaian celahnya sudah
      dicoba di laptop dan lolos. Bila gagal, berhenti di sini; situs tidak terpengaruh.
- [ ] Catat SHA commit merge, 40 karakter.
- [ ] Supaya VPS bisa mengambil image, pilih salah satu: jadikan package `zledger` publik di GitHub (isinya kode yang sudah
      publik, tanpa rahasia), atau jalankan `docker login ghcr.io` di VPS dengan token yang hanya boleh `read:packages`.

Jangan merge PR frontend dulu.

## 3. Pasang backend

- [ ] Ambil berkas `deploy/` yang baru. Container yang berjalan belum tersentuh:

```bash
cd /opt/zledger && git fetch origin && git merge --ff-only <SHA>
cd deploy
```

- [ ] Tambahkan ke `deploy/.env`. Jangan mengubah `DB_PASSWORD` dan `JWT_SECRET`:

```
OWNER_ADMIN_USERNAME=owner-admin
OWNER_ADMIN_PASSWORD=<buat dengan: openssl rand -hex 24>
COMPOSE_FILE=compose.yaml:compose.shared-proxy.yaml
```

  Baris `COMPOSE_FILE` hanya untuk VPS dengan Caddy bersama. Simpan password-nya di pengelola password Anda. Baris
  `COMPOSE_PROFILES=kafka` yang sudah ada dibiarkan.

- [ ] Backup, uji, dan **salin ke luar VPS**:

```bash
./backup.sh && ./verify-backup.sh
```

```bash
scp "<user>@<ip-vps>:/var/backups/zledger/zledger-*" .     # dijalankan di komputer Anda
```

Backup berisi data pengguna dan hash password, jadi simpan di tempat pribadi.

- [ ] Catat image yang sekarang, untuk jaga-jaga:

```bash
docker inspect -f '{{.Image}}' "$(docker ps -q --filter label=com.docker.compose.project=zledger --filter label=com.docker.compose.service=app)"
```

- [ ] Pasang:

```bash
./release.sh ghcr.io/ridwanafazn/zledger:<SHA>
```

Baris terakhir harus `rilis ... sehat`. Bila versi baru tidak sehat dalam 3 menit, skrip memasang kembali versi lama sendiri; lanjutkan ke
[Mundur](#mundur), bagian "Sesudah versi lama berjalan".

## 4. Perbarui Caddy

Aplikasi sudah melayani, tetapi `/actuator/health` menjawab `404` sampai langkah ini selesai.

- [ ] Cadangkan Caddyfile proxy, lalu ganti **hanya blok zLedger** sesuai `Caddyfile.shared-proxy.example`.
- [ ] Periksa dulu, baru muat ulang, di dalam container Caddy: `caddy validate --config /etc/caddy/Caddyfile`, lalu
      `caddy reload --config /etc/caddy/Caddyfile`.
- [ ] Dari komputer Anda:

```bash
curl -s https://<DOMAIN>/actuator/health                                          # {"status":"UP"...}
curl -s -o /dev/null -w '%{http_code}\n' https://<DOMAIN>/actuator/prometheus     # 404
```

- [ ] Situs lain di Caddy yang sama masih terbuka.

## 5. Lengkapi data demo

- [ ] Menambah voucher potongan belanja; yang sudah ada dilewati:

```bash
read -rsp 'Password owner-admin: ' OWNER_ADMIN_PASSWORD; echo; export OWNER_ADMIN_PASSWORD
./seed-demo.sh https://<DOMAIN>
```

- [ ] Jangan menjalankan `seed-simulation.sh`. Data 500 toko itu tidak bisa dihapus lagi.

Migrasi mengisi 120 stok untuk setiap produk di toko pertama. Bila habis, tambahkan lewat pembelian dan pengiriman di aplikasi.

## 6. Pasang frontend

Selama jeda ini frontend lama tetap bisa dipakai belanja; hanya tab Sistem dan uji konkurensinya yang gagal.

- [ ] Merge [PR frontend](https://github.com/ridwanafazn/finledger-pos/pull/1) dengan **Create a merge commit**.
- [ ] Lihat kolom sumber di Vercel → Deployments. Tidak terlihat integrasi GitHub di repo ini, jadi kemungkinan rilisnya manual:

```bash
git checkout main && git pull
npx vercel --prod
```

- [ ] Variabel di Vercel tidak perlu ditambah. Pastikan `NEXT_PUBLIC_API_URL` tetap `https://<DOMAIN>/api/v1`.

## 7. Periksa hasilnya

- [ ] Sebagai `customer`: pesan satu barang, bayar, dan lihat poinnya masuk dalam beberapa detik.
- [ ] Sebagai `merchant`: halaman waralaba terbuka.
- [ ] Sebagai `admin`: `/proof` tab Konkurensi dan Integritas lolos, dan tombol yang mengubah data ditolak.
- [ ] Sebagai `owner-admin`: buka Pengguna, saring peran Admin. **Nonaktifkan admin yang bukan milik Anda.** Di versi lama siapa pun bisa
      masuk sebagai `admin` dan membuat admin baru.
- [ ] Tidak ada pesanan tertahan dan tidak ada error baru:

```bash
docker compose exec -T postgres psql -U finledger -d finledger -c "SELECT order_id, kind, last_error FROM order_sagas WHERE status = 'RUNNING'"
docker compose logs --since 15m app | grep " ERROR " | tail
free -h
```

- [ ] Pasang jadwal backup harian (`deploy/README.md`, bagian Backup) dan isi `BACKUP_REMOTE`.
- [ ] Catat sisa RAM dan hasil uji restore di `docs/07_PROGRESS_LOG.md`. Ini menutup F1.1 dan F1.5.

## Mundur

**Mundur bila** login atau pembayaran gagal dan sebabnya belum jelas dalam 15 menit, rekonsiliasi menemukan selisih, atau aplikasi berulang
kali mati. Masalah tampilan saja cukup diperbaiki dengan rilis berikutnya.

| Sudah sampai | Yang dikembalikan |
|---|---|
| Langkah 2 | Tidak ada; VPS belum berubah |
| Langkah 3 | Backend |
| Langkah 4 atau 5 | Backend, lalu blok Caddy |
| Langkah 6 atau 7 | Frontend, backend, lalu blok Caddy |

1. **Frontend**, bila sudah dirilis: Vercel → Deployments → versi sebelumnya → Instant Rollback. Frontend baru tidak bisa memakai backend
   lama.
2. **Tunggu pekerjaan pesanan selesai.** Kueri `order_sagas` di langkah 7 harus kosong. Versi lama tidak bisa menyelesaikannya.
3. **Backend:**

```bash
SKIP_PULL=yes ./release.sh "$(docker image inspect -f '{{.Id}}' zledger-engine:previous)"
```

   Pakai id seperti di atas, bukan nama `:previous`, karena `release.sh` memindahkan nama itu lebih dulu.
4. **Caddy:** kembalikan Caddyfile cadangan, validasi, muat ulang.

### Sesudah versi lama berjalan

Databasenya tetap di skema baru, dan itu aman. Yang perlu diketahui:

- **Login `merchant` gagal** karena perannya tidak dikenal versi lama. Perintah ini memulihkannya (sudah dicoba):

```bash
docker compose exec -T postgres psql -U finledger -d finledger \
  -c "DELETE FROM app_user_roles WHERE role NOT IN ('ADMIN','MERCHANT','CUSTOMER')"
```

  Saat naik lagi, berikan ulang peran itu lewat halaman Pengguna.
- **Akun `admin` publik bisa mengubah data lagi**, seperti sebelum rilis.
- Pesanan yang dibuat di versi baru tidak terlihat. Jangan membatalkan pembayaran berkunci `ORDER-PAY-` lewat `/pengembalian`; uangnya
  bisa kembali dua kali.

### Jalan terakhir: memulihkan backup

Hanya bila datanya rusak. Semua transaksi sesudah backup hilang:

```bash
./restore.sh /var/backups/zledger/<file>.dump
```

Backup dari langkah 3 masih berskema V11. Pasang versi lama dulu; bila tidak, versi baru akan menaikkan skemanya lagi saat menyala.
