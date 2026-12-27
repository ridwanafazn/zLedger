# Deploy FinLedger Engine ke VPS

Stack: Caddy (HTTPS) → aplikasi Spring Boot → PostgreSQL 16, Redis 7, Kafka (opsional).
Hanya port 80/443 yang terbuka ke luar; database, Redis dan Kafka tetap internal.

## Anggaran memori (VPS 4 GB)

| Layanan | Batas | Terukur (idle, uji lokal) |
|---|---|---|
| aplikasi (JVM, heap 640 MB) | 1 GB | ~630 MB |
| PostgreSQL | 512 MB | ~55 MB |
| Redis | 192 MB | ~4 MB |
| Caddy | 128 MB | ~15 MB |
| Kafka (opsional) | 768 MB | ~320 MB |

Tanpa Kafka sekitar 0,7 GB, dengan Kafka sekitar 1,0 GB saat idle; sisakan ruang untuk beban
(Proof Center menembakkan puluhan request sekaligus). Periksa sisa RAM sebelum memutuskan (langkah 1).

## 1. Pemeriksaan awal di VPS

```bash
free -h            # kolom "available": >= 1,5 GB untuk stack penuh, >= 1 GB tanpa Kafka
docker ps          # lihat apa yang sudah jalan
docker compose version   # perlu v2.20 atau lebih baru
df -h /            # perlu sekitar 5 GB untuk image dan build
```

Build Maven di dalam Docker memakai sekitar 1 GB sementara. Bila RAM mepet, tambahkan swap:

```bash
fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile && swapon /swapfile
echo '/swapfile none swap sw 0 0' >> /etc/fstab
```

Bila `available` kurang dari ~1,5 GB, hapus baris `COMPOSE_PROFILES=kafka` dari `deploy/.env`
(checkout tetap jalan, tetapi A-Poin tidak pernah masuk sampai Kafka dinyalakan).

## 2. Domain

Compose meminta sertifikat HTTPS lewat Let's Encrypt, jadi `DOMAIN` harus sudah menunjuk ke IP VPS.

- Domain sendiri (disarankan): buat A record, mis. `api.ridwanafazn.my.id` → IP VPS, lalu isi `DOMAIN=api.ridwanafazn.my.id`.
- Tanpa domain: `DOMAIN=<ip-dengan-tanda-minus>.sslip.io` (mis. IP `1.2.3.4` → `1-2-3-4.sslip.io`). Cepat, tapi
  `sslip.io` dipakai bersama banyak orang sehingga penerbitan sertifikat bisa kena batas laju.

Pastikan port 80 dan 443 terbuka di firewall VPS (Let's Encrypt memakai port 80 untuk validasi).

## 3. Pasang kode dan konfigurasi

```bash
git clone https://github.com/ridwanafazn/zLedger.git /opt/zledger
cd /opt/zledger/deploy
cp .env.example .env && nano .env      # isi semua nilai; lihat catatan di dalam file
```

Atau salin `deploy/.env` yang sudah dibuat di komputer lokal (jangan di-commit):

```bash
scp deploy/.env root@<ip-vps>:/opt/zledger/deploy/.env
```

## 4. Jalankan

```bash
cd /opt/zledger/deploy
docker compose up -d --build
docker compose ps
docker compose logs -f app      # tunggu baris "Started FinLedgerEngineApplication"
```

Pertama kali, build memakan beberapa menit. Flyway membuat skema (V1 sampai V11) dan menyemai tiga akun
(`admin`, `merchant`, `customer`) memakai password dari `.env`.

## 5. Isi akun demo

Database baru tidak punya dompet demo (`demo-customer`, `customer`, `merchant`) dan akun `merch-001`,
jadi kiosk belum bisa checkout. User non-admin hanya bisa memakai dompet yang `ownerId`-nya sama dengan
username-nya, sehingga skrip ini juga perlu dijalankan ulang di database lama.
Jalankan dari komputer mana pun yang punya `bash` dan `curl`:

```bash
ADMIN_PASSWORD='<password admin dari .env>' ./seed-demo.sh https://<DOMAIN>
```

Skrip ini juga membuat tiga voucher contoh (`KOPI-SUSU`, `TAS-KAIN`, `TELUR-10`) yang berlaku sampai akhir tahun
berikutnya. Aman diulang: yang sudah ada dilewati, dan voucher yang dihentikan admin tidak diaktifkan lagi.

## 6. Arahkan frontend

Di Vercel (project `finledger-pos`) → Settings → Environment Variables:

```
NEXT_PUBLIC_API_URL = https://<DOMAIN>/api/v1
```

Nilai `NEXT_PUBLIC_*` ikut di-build, jadi lakukan **redeploy** sesudah mengubahnya.
Frontend memanggil backend lewat proxy server-ke-server (`/api/backend`), sehingga CORS tidak jadi masalah.

Halaman login menampilkan tiga akun demo yang bisa diklik (`customer`, `merchant`, `admin`) dengan
password publik `customer123`, `merchant123`, `admin123`. Password itu harus sama dengan
`CUSTOMER_PASSWORD`, `MERCHANT_PASSWORD`, `ADMIN_PASSWORD` di `deploy/.env`. Bila Anda menggantinya di
backend, isi juga `NEXT_PUBLIC_DEMO_CUSTOMER_PASSWORD`, `NEXT_PUBLIC_DEMO_MERCHANT_PASSWORD` dan
`NEXT_PUBLIC_DEMO_ADMIN_PASSWORD` di Vercel. Set `NEXT_PUBLIC_SHOW_DEMO_ACCOUNTS=false` untuk
menyembunyikan bagian itu.

## 7. Verifikasi

```bash
curl -s https://<DOMAIN>/actuator/health            # {"status":"UP"...}
curl -s -o /dev/null -w '%{http_code}\n' https://<DOMAIN>/actuator/env   # harus 404
```

Buka frontend, login, lakukan satu checkout, lalu jalankan keempat tab di `/proof`
(Idempotency, Concurrency, Integrity, System).

## Operasi sehari-hari

```bash
cd /opt/zledger/deploy
git pull && docker compose up -d --build     # perbarui
docker compose logs -f app                   # log
docker compose restart app                   # restart aplikasi saja
docker compose down                          # hentikan (data tetap di volume)
```

Backup database (jalankan terjadwal lewat cron bila perlu):

```bash
docker compose exec -T postgres pg_dump -U finledger finledger | gzip > /root/zledger-$(date +%F).sql.gz
```

Pulihkan: `gunzip -c file.sql.gz | docker compose exec -T postgres psql -U finledger finledger`.

## VPS yang sudah punya Caddy (port 80/443 terpakai)

Bila VPS sudah menjalankan reverse proxy lain, jangan jalankan service `caddy` di stack ini.
Pakai override dan jalankan service yang diperlukan saja:

```bash
cd /opt/zledger/deploy
docker compose -f compose.yaml -f compose.shared-proxy.yaml up -d --build postgres redis kafka app
```

Lalu tambahkan blok di `Caddyfile.shared-proxy.example` ke Caddyfile proxy yang sudah ada
(cadangkan dulu, jalankan `caddy validate`, baru `caddy reload`). Nama jaringan di
`compose.shared-proxy.yaml` harus sama dengan jaringan Docker milik proxy itu. Perbarui dengan
perintah `up -d --build` yang sama; jangan memakai `docker compose up` tanpa nama service.

Catatan: `DOMAIN` tetap harus ada di `.env` karena compose memeriksa seluruh file.

## Yang terbuka ke internet

Caddy hanya meneruskan `/api/*`, `/actuator/health`, `/actuator/prometheus`, dan dokumentasi
(`/swagger-ui*`, `/v3/api-docs*`). Sisanya dijawab 404.

- `/actuator/prometheus` sengaja terbuka karena tab System di Proof Center membacanya dari server Vercel,
  yang tidak punya IP tetap. Isinya hanya metrik agregat.
- Swagger terbuka agar dokumentasi API bisa dilihat. Hapus `/swagger-ui*` dan `/v3/api-docs*` dari
  `deploy/Caddyfile` bila tidak ingin dipublikasikan.
- Ketiga akun demo, termasuk `admin`, sengaja dibuat publik agar portofolio bisa dicoba. Admin bisa membuat
  user dan voucher serta menonaktifkan user lewat API, jadi pengunjung bisa mengubah data demo (misalnya
  menonaktifkan akun `customer`). Bila itu terjadi, pulihkan dengan `docker compose down -v` lalu
  `up -d` dan jalankan ulang `seed-demo.sh` (semua data demo ikut terhapus), atau batasi akses admin
  dengan menyembunyikannya dari halaman login.
- Jangan membuka port 5432, 6379 atau 9092 di firewall; compose memang tidak mempublikasikannya.
