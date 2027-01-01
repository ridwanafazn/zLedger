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

Pertama kali, build memakan beberapa menit. Flyway membuat skema dan menyemai tiga akun demo
(`admin`, `merchant`, `customer`) serta admin Anda sendiri (`OWNER_ADMIN_USERNAME`) memakai password dari `.env`.

## 5. Isi akun demo

Database baru tidak punya dompet demo (`demo-customer`, `customer`, `merchant`) dan akun `merch-001`,
jadi kiosk belum bisa checkout. User non-admin hanya bisa memakai dompet yang `ownerId`-nya sama dengan
username-nya, sehingga skrip ini juga perlu dijalankan ulang di database lama.
Jalankan dari komputer mana pun yang punya `bash` dan `curl`:

```bash
OWNER_ADMIN_PASSWORD='<dari .env>' ./seed-demo.sh https://<DOMAIN>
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
curl -s -o /dev/null -w '%{http_code}\n' https://<DOMAIN>/actuator/prometheus   # harus 404
```

Buka frontend, login, lakukan satu checkout, lalu jalankan keempat tab di `/proof`
(Idempotency, Concurrency, Integrity, System).

## Operasi sehari-hari

```bash
cd /opt/zledger/deploy
docker compose logs -f app                   # log
docker compose restart app                   # restart aplikasi saja
docker compose down                          # hentikan (data tetap di volume)
```

### Memasang versi baru

Untuk rilis pertama dari versi lama ke F6, ikuti [RELEASE-F6.md](RELEASE-F6.md).

```bash
git pull
./release.sh ghcr.io/ridwanafazn/zledger:<sha commit di main>
```

Skrip ini membackup database, menguji backup itu dengan memulihkannya ke PostgreSQL sementara, menarik image,
lalu mengganti container aplikasi. Bila aplikasi tidak sehat dalam 180 detik, versi sebelumnya dipasang lagi.
Database tidak ikut dikembalikan; versi sebelumnya berjalan di atas skema yang baru.

**Sebelum rollback ke F4 dari F5**, pastikan tidak ada pekerjaan pesanan yang tertahan. F4 tidak mengenalnya, jadi uang yang sudah
terpotong untuk pesanan itu tidak akan pernah ditandai lunas. Hasil kueri ini harus kosong; bila tidak, biarkan F5 menyala sampai
kosong (`last_error` menjelaskan apa yang ditunggu):

```bash
docker compose exec -T postgres psql -U finledger -d finledger \
  -c "SELECT order_id, kind, attempts, last_error FROM order_sagas WHERE status = 'RUNNING'"
```

`release.sh` mengembalikan versi lama sendiri hanya bila F5 gagal menyala. Jalankan juga kueri di atas setelah itu terjadi.

**Setelah rollback ke F3 dari F4**, semua belanja tetap jalan dan barang yang ditarik tetap tidak bisa dijual. Barang yang sedang di
jalan baru bisa diterima setelah F4 dipasang lagi. Barang yang dijual selama rollback tidak mengurangi batch-nya, jadi rekonsiliasi
stok bisa menunjukkan selisih batch sampai barang itu bergerak lagi; jumlah stoknya sendiri tetap benar.

**Setelah rollback ke versi sebelum F3**, checkout lama berjalan lagi, tetapi pesanan tidak terlihat dan stok yang ditahannya baru
dilepas setelah F3 dipasang kembali. Selama itu jangan membatalkan pembayaran berkunci `ORDER-PAY-` lewat `/pengembalian`: versi itu tidak
mengenal pesanan, sehingga uangnya bisa dikembalikan dua kali.

**Setelah rollback ke versi sebelum F1.4**, login pengguna yang punya role baru (termasuk akun demo `merchant`) dan
daftar pengguna gagal, karena versi lama tidak mengenal role itu. Belanja dan akun lain tetap jalan. Bila akan lama
memakai versi lama, hapus role baru; setelah naik lagi, berikan ulang lewat halaman Pengguna:

```bash
docker compose exec -T postgres psql -U finledger -d finledger \
  -c "DELETE FROM app_user_roles WHERE role NOT IN ('ADMIN','MERCHANT','CUSTOMER')"
```

Uji restore memakai sekitar 256 MB RAM sementara; lihat `free -h` dulu. Image di GitHub Container Registry
bersifat privat sampai Anda mengubahnya jadi publik di halaman package, atau jalankan `docker login ghcr.io` di VPS.

Workflow **Deploy** di GitHub Actions menjalankan perintah yang sama lewat SSH. Buat dulu environment
`production` berisi secret `VPS_HOST`, `VPS_USER`, `VPS_SSH_KEY`, dan `VPS_KNOWN_HOSTS`.

Yang perlu dilakukan sekali saat pindah dari versi sebelum port 8081:

1. Sebelum `release.sh`, isi `OWNER_ADMIN_PASSWORD` di `deploy/.env`. Bila VPS memakai proxy bersama, isi juga
   `COMPOSE_FILE=compose.yaml:compose.shared-proxy.yaml`; `release.sh` menolak jalan bila ini terlupa.
2. Perbarui blok zLedger di Caddyfile sesuai contoh terbaru, tepat setelah `release.sh` selesai.
   Bila versi lama dipasang kembali, kembalikan juga blok Caddyfile-nya.
3. Deploy frontend versi baru segera sesudahnya. Frontend lama membaca metrik dari alamat yang sudah ditutup, dan
   uji konkurensinya butuh admin yang bisa menulis.
4. Periksa akun admin lain di halaman Pengguna (saring Peran: Admin). Sebelum versi ini siapa pun bisa masuk sebagai
   `admin` dan membuat admin baru; akun seperti itu tidak ikut menjadi read-only, jadi nonaktifkan yang bukan milik Anda.

**Mulai F2, kiosk mengambil produk dari API.** Pasang backend dulu, baru frontend. Bila backend dikembalikan ke versi sebelum F2,
kembalikan juga frontend-nya, karena versi lama tidak punya `/products`.

### Data simulasi (pilihan)

`./seed-simulation.sh` menambah 500 toko, 5 DC, 5.000 produk, dan sekitar 700.000 pergerakan stok (±430 MB). Riwayat stok hanya
bisa ditambah, jadi data ini tidak bisa dihapus lewat aplikasi; satu-satunya jalan kembali adalah backup yang dibuat skrip itu.
Untuk VPS kecil: `STORES=50 SKUS=1000 PER_STORE=300 ./seed-simulation.sh`.

### Backup

```bash
./backup.sh            # /var/backups/zledger, disimpan 14 hari
./verify-backup.sh     # pulihkan backup terbaru ke database sementara, lalu cek isi dan selisih ledger
./restore.sh <file>    # ganti isi database; yang lama dibackup dulu
```

Jadwalkan lewat cron (`crontab -e`), tiap hari jam 02.00:

```
0 2 * * * cd /opt/zledger/deploy && { ./backup.sh && ./verify-backup.sh; } >> /var/log/zledger-backup.log 2>&1
```

Backup di VPS yang sama hilang bila VPS-nya hilang. Isi `BACKUP_REMOTE` dengan tujuan rclone untuk menyalinnya keluar.
Isi Redis (sesi masuk dan kunci idempotency) tidak dibackup: setelah VPS dibangun ulang, pengguna cukup masuk lagi.

### Merekam JFR

Di image Alpine ini JFR gagal menulis file hasilnya (`Unable to complete I/O operation`; terlihat di Docker Desktop, belum dicoba di VPS).
Rekaman mentahnya tetap utuh, jadi simpan foldernya dengan menambahkan ini ke `JAVA_TOOL_OPTIONS`:

```
-XX:FlightRecorderOptions=repository=/tmp/jfr,preserve-repository=true -XX:StartFlightRecording=delay=60s,duration=60s,settings=profile
```

Salin keluar sebelum container dibuat ulang: `docker compose cp app:/tmp/jfr ./jfr`, lalu buka file `.jfr` di dalamnya.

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
`release.sh` setelah mengisi `COMPOSE_FILE=compose.yaml:compose.shared-proxy.yaml` di `.env`;
jangan memakai `docker compose up` tanpa nama service.

Catatan: `DOMAIN` tetap harus ada di `.env` karena compose memeriksa seluruh file.

## Yang terbuka ke internet

Caddy hanya meneruskan `/api/*`, `/actuator/health`, dan dokumentasi
(`/swagger-ui*`, `/v3/api-docs*`). Sisanya dijawab 404. Metrik Prometheus ada di port 8081 yang tidak dibuka;
Pusat bukti membaca angkanya lewat `GET /api/v1/admin/metrics` dengan token admin.

- Swagger terbuka agar dokumentasi API bisa dilihat. Hapus `/swagger-ui*` dan `/v3/api-docs*` dari
  `deploy/Caddyfile` bila tidak ingin dipublikasikan.
- Password ketiga akun demo sengaja dipublikasikan. `admin` hanya bisa melihat dan menjalankan dua uji di Pusat bukti,
  tetapi ia tetap bisa membaca daftar pengguna dan transaksi, termasuk milik orang yang mendaftar sendiri.
  Set `ADMIN_READ_ONLY=false` hanya di komputer lokal.
- Batas percobaan masuk dihitung per username dan alamat IP. Lewat frontend di Vercel, alamat yang terlihat adalah
  milik Vercel, jadi praktis batasnya per username.
- Jangan membuka port 5432, 6379, 8081 atau 9092 di firewall; compose memang tidak mempublikasikannya.
