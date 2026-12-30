-- Dipanggil seed-simulation.sh dalam satu transaksi. Tanpa random(): dua kali dijalankan hasilnya sama.

-- 50 barang x 20 merek x 5 ukuran = 5.000 SKU. Mereknya karangan.
WITH items (n, name, category, unit, price) AS (
    SELECT row_number() OVER (), * FROM (VALUES
        ('Beras Medium', 'Sembako', 'kg', 14500), ('Gula Pasir', 'Sembako', 'kg', 18000),
        ('Tepung Terigu', 'Sembako', 'kg', 13000), ('Minyak Goreng', 'Sembako', 'L', 19500),
        ('Garam Halus', 'Sembako', 'pak', 4000), ('Kecap Manis', 'Sembako', 'botol', 12500),
        ('Saus Sambal', 'Sembako', 'botol', 11000), ('Santan', 'Sembako', 'kotak', 6500),
        ('Kacang Hijau', 'Sembako', 'kg', 26000), ('Bihun Jagung', 'Sembako', 'pak', 7500),
        ('Air Mineral', 'Minuman', 'botol', 3500), ('Teh Celup', 'Minuman', 'kotak', 9000),
        ('Kopi Bubuk', 'Minuman', 'pak', 15500), ('Susu UHT', 'Minuman', 'kotak', 7000),
        ('Sirup Jeruk', 'Minuman', 'botol', 21000), ('Jus Jambu', 'Minuman', 'kotak', 8500),
        ('Teh Melati', 'Minuman', 'botol', 4500), ('Minuman Cokelat', 'Minuman', 'pak', 13500),
        ('Kelapa Muda', 'Minuman', 'botol', 10500), ('Susu Kedelai', 'Minuman', 'kotak', 6000),
        ('Mi Goreng', 'Makanan', 'pak', 3200), ('Mi Kuah Ayam', 'Makanan', 'pak', 3100),
        ('Sarden Kaleng', 'Makanan', 'kaleng', 12000), ('Kornet Sapi', 'Makanan', 'kaleng', 24000),
        ('Sosis Ayam', 'Makanan', 'pak', 17500), ('Bakso Sapi', 'Makanan', 'pak', 28000),
        ('Roti Tawar', 'Makanan', 'pak', 16000), ('Selai Kacang', 'Makanan', 'botol', 25500),
        ('Abon Ayam', 'Makanan', 'pak', 19000), ('Bubur Instan', 'Makanan', 'pak', 5500),
        ('Keripik Singkong', 'Snack', 'pak', 9500), ('Keripik Tempe', 'Snack', 'pak', 11500),
        ('Biskuit Kelapa', 'Snack', 'pak', 8000), ('Wafer Cokelat', 'Snack', 'pak', 7000),
        ('Kacang Atom', 'Snack', 'pak', 10000), ('Permen Asam', 'Snack', 'pak', 6000),
        ('Cokelat Batang', 'Snack', 'batang', 14000), ('Kerupuk Udang', 'Snack', 'pak', 12500),
        ('Stik Keju', 'Snack', 'pak', 13000), ('Popcorn Manis', 'Snack', 'pak', 9000),
        ('Sabun Mandi', 'Perawatan', 'batang', 4500), ('Sampo', 'Perawatan', 'botol', 23000),
        ('Pasta Gigi', 'Perawatan', 'tube', 11500), ('Sikat Gigi', 'Perawatan', 'buah', 8500),
        ('Deterjen Bubuk', 'Perawatan', 'pak', 18500), ('Sabun Cuci Piring', 'Perawatan', 'botol', 13500),
        ('Pelembut Pakaian', 'Perawatan', 'botol', 16500), ('Tisu Wajah', 'Perawatan', 'pak', 12000),
        ('Pembersih Lantai', 'Perawatan', 'botol', 15000), ('Popok Bayi', 'Perawatan', 'pak', 48000)
    ) AS v (name, category, unit, price)
), brands (n, brand) AS (
    SELECT row_number() OVER (), * FROM unnest(ARRAY[
        'Anggrek Emas', 'Bintang Laut', 'Cemara', 'Dewi Padi', 'Embun Pagi', 'Fajar Baru', 'Gunung Salju', 'Harum Desa',
        'Intan Jaya', 'Jempol Rasa', 'Kebun Raya', 'Lumbung', 'Mawar Putih', 'Nusa Rasa', 'Oase', 'Pelita',
        'Rumah Kita', 'Sawah Hijau', 'Tiga Daun', 'Warna Alam'])
), numbered AS (
    SELECT row_number() OVER (ORDER BY s.size, b.n, i.n) AS n, i.name, i.category, i.unit, i.price, b.brand, s.size
      FROM items i CROSS JOIN brands b CROSS JOIN (VALUES (1), (2), (3), (5), (10)) AS s (size)
)
INSERT INTO products (sku, name, category, unit, price)
SELECT 'sim-' || lpad(n::text, 5, '0'), name || ' ' || brand, category, size || ' ' || unit,
       round(price * size * (100 - size) / 100 * (90 + n % 21) / 100 / 100) * 100
  FROM numbered WHERE n <= :skus;

INSERT INTO locations (code, type, name, city)
SELECT 'sim-dc-' || n, 'DC', 'DC ' || city, city
  FROM unnest(ARRAY['Cikarang', 'Bandung', 'Semarang', 'Surabaya', 'Medan']) WITH ORDINALITY AS c (city, n);

INSERT INTO locations (code, type, name, city, address, ownership, ledger_owner_id)
SELECT 'sim-toko-' || lpad(n::text, 3, '0'), 'STORE', 'Kiosq ' || city || ' ' || street, city,
       'Jalan ' || street || ' No. ' || n, CASE WHEN n % 5 = 0 THEN 'FRANCHISE' ELSE 'OWNED' END,
       'store-sim-toko-' || lpad(n::text, 3, '0')
  FROM (SELECT row_number() OVER (ORDER BY s.n, c.n) AS n, city, street
          FROM unnest(ARRAY['Subang', 'Bandung', 'Bekasi', 'Bogor', 'Depok', 'Karawang', 'Purwakarta', 'Cirebon', 'Garut',
                            'Tasikmalaya', 'Jakarta', 'Tangerang', 'Serang', 'Semarang', 'Solo', 'Yogyakarta', 'Tegal',
                            'Surabaya', 'Malang', 'Kediri', 'Denpasar', 'Medan', 'Palembang', 'Makassar', 'Balikpapan'])
                 WITH ORDINALITY AS c (city, n)
         CROSS JOIN unnest(ARRAY['Melati', 'Kenanga', 'Merdeka', 'Pahlawan', 'Sudirman', 'Diponegoro', 'Kartini', 'Veteran',
                                 'Cempaka', 'Flamboyan', 'Raya Timur', 'Raya Barat', 'Pasar Baru', 'Stasiun', 'Alun-Alun',
                                 'Mangga', 'Rambutan', 'Gajah Mada', 'Hasanuddin', 'Pemuda'])
                 WITH ORDINALITY AS s (street, n)) x
 WHERE n <= :stores;

INSERT INTO accounts (id, owner_id, account_name, account_type, currency)
SELECT gen_random_uuid(), l.ledger_owner_id, l.name || ' - ' || c, 'REVENUE', c::currency
  FROM locations l CROSS JOIN unnest(ARRAY['IDR', 'A_POIN']) AS c WHERE l.code LIKE 'sim-toko-%';

-- Toko menjual sebagian barang simulasi dan semua barang satuan lain; DC menyimpan semuanya.
CREATE TEMP TABLE sim_stock ON COMMIT DROP AS
SELECT l.id AS location_id, p.sku, h,
       CASE WHEN l.type = 'DC' THEN 2000 + h % 8000 ELSE 20 + h % 180 END AS opening
  FROM locations l
 CROSS JOIN products p
 CROSS JOIN LATERAL (SELECT abs(hashtext(l.code || p.sku)::bigint)::int AS h) x
 WHERE l.code LIKE 'sim-%' AND p.kind = 'SIMPLE'
   AND (l.type = 'DC' OR p.sku NOT LIKE 'sim-%' OR h % :skus < :per_store);

INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after, source_type, source_id,
                             source_line, actor, created_at)
SELECT location_id, sku, 'INITIAL', opening, opening, 'OPENING', location_id::text, sku, 'simulasi', now() - interval '30 days'
  FROM sim_stock s ORDER BY s.location_id, s.sku;

-- Sebagian barang sudah terjual: 1 dari 20 habis, 1 dari 10 tinggal sedikit, sisanya berkurang separuh.
INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after, source_type, source_id,
                             source_line, actor, created_at)
SELECT location_id, sku, 'SALE', remaining - opening, remaining, 'SIMULASI', location_id::text, sku, 'simulasi',
       now() - interval '1 day'
  FROM (SELECT *, CASE WHEN h % 20 = 0 THEN 0 WHEN h % 10 = 1 THEN 1 + h % 9 ELSE opening / 2 END AS remaining
          FROM sim_stock WHERE h % 3 = 0) s
 ORDER BY s.location_id, s.sku;

INSERT INTO stock_balances (location_id, sku, on_hand)
SELECT m.location_id, m.sku, sum(m.quantity_delta)
  FROM stock_movements m JOIN locations l ON l.id = m.location_id
 WHERE l.code LIKE 'sim-%' GROUP BY m.location_id, m.sku ORDER BY m.location_id, m.sku;
