-- F2.0 Katalog: produk satuan dan paket (docs/08).
CREATE TABLE products (
    sku        VARCHAR(64)   NOT NULL PRIMARY KEY,
    name       VARCHAR(160)  NOT NULL,
    category   VARCHAR(32)   NOT NULL,
    unit       VARCHAR(32)   NOT NULL,
    price      NUMERIC(19,4) NOT NULL,
    image_url  VARCHAR(512),
    -- COVER memenuhi bingkai, TOP memenuhi dengan bagian atas tetap terlihat, CONTAIN tanpa dipotong.
    image_fit  VARCHAR(16)   NOT NULL DEFAULT 'COVER',
    kind       VARCHAR(16)   NOT NULL DEFAULT 'SIMPLE',
    status     VARCHAR(16)   NOT NULL DEFAULT 'ACTIVE',
    version    BIGINT        NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ   NOT NULL DEFAULT now(),

    CONSTRAINT ck_products_sku CHECK (sku ~ '^[a-z0-9-]{3,64}$'),
    CONSTRAINT ck_products_price CHECK (price > 0 AND price = trunc(price)),
    CONSTRAINT ck_products_image_fit CHECK (image_fit IN ('COVER', 'TOP', 'CONTAIN')),
    CONSTRAINT ck_products_kind CHECK (kind IN ('SIMPLE', 'BUNDLE')),
    CONSTRAINT ck_products_status CHECK (status IN ('ACTIVE', 'INACTIVE'))
);
-- Urutan rak: produk berfoto lebih dulu, lalu nama. Dipakai dengan dan tanpa saringan kategori.
CREATE INDEX idx_products_shelf ON products ((image_url IS NULL), name, sku) WHERE status = 'ACTIVE';
CREATE INDEX idx_products_category ON products (category, (image_url IS NULL), name, sku) WHERE status = 'ACTIVE';

-- Paket satu tingkat: komponennya harus SIMPLE, diperiksa di service.
CREATE TABLE product_components (
    bundle_sku    VARCHAR(64) NOT NULL REFERENCES products (sku),
    component_sku VARCHAR(64) NOT NULL REFERENCES products (sku),
    quantity      INTEGER     NOT NULL,

    CONSTRAINT pk_product_components PRIMARY KEY (bundle_sku, component_sku),
    CONSTRAINT ck_product_components_qty CHECK (quantity > 0),
    CONSTRAINT ck_product_components_self CHECK (bundle_sku <> component_sku)
);
CREATE INDEX idx_product_components_component ON product_components (component_sku);

-- Rak yang selama ini ditulis tetap di frontend. SKU-nya sama, jadi keranjang yang sedang terbuka tetap cocok.
INSERT INTO products (sku, name, category, unit, price, image_fit, image_url) VALUES
    ('beras-pandan-5kg', 'Beras Pandan Wangi', 'Sembako', '5 kg', 72000, 'COVER',
     'https://upload.wikimedia.org/wikipedia/commons/thumb/6/6e/Uncooked_ST25_rice_on_bamboo_surface.jpg/500px-Uncooked_ST25_rice_on_bamboo_surface.jpg'),
    ('minyak-goreng-2l', 'Bimoli Minyak Goreng', 'Sembako', '2 L', 38500, 'TOP',
     'https://images.openfoodfacts.org/images/products/899/262/802/0152/front_id.8.400.jpg'),
    ('telur-ayam-1kg', 'Telur Ayam Negeri', 'Sembako', '1 kg', 28000, 'COVER',
     'https://upload.wikimedia.org/wikipedia/commons/thumb/c/c1/Brown-eggs.jpg/500px-Brown-eggs.jpg'),
    ('indomie-goreng-5', 'Indomie Goreng', 'Makanan', '5 bungkus', 15000, 'CONTAIN',
     'https://images.openfoodfacts.org/images/products/008/968/601/0947/front_en.72.400.jpg'),
    ('susu-ultra-1l', 'Ultra Milk Full Cream', 'Minuman', '1 L', 19800, 'TOP',
     'https://images.openfoodfacts.org/images/products/899/800/901/0613/front_en.61.400.jpg'),
    ('tehbotol-kotak-6', 'Tehbotol Sosro Kotak', 'Minuman', '6 x 250 ml', 24000, 'TOP',
     'https://images.openfoodfacts.org/images/products/899/600/614/2511/front_en.44.400.jpg'),
    ('kopi-kapal-api', 'Kapal Api Special Mix', 'Minuman', '10 x 23 g', 21000, 'CONTAIN',
     'https://images.openfoodfacts.org/images/products/899/100/213/5376/front_en.11.400.jpg'),
    ('chitato-65g', 'Chitato Beef Mala', 'Snack', '65 g', 12500, 'CONTAIN',
     'https://images.openfoodfacts.org/images/products/008/968/673/4065/front_en.9.400.jpg'),
    ('lifebuoy-100g', 'Lifebuoy Body Wash', 'Perawatan', '100 g', 18500, 'CONTAIN',
     'https://images.openbeautyfacts.org/images/products/899/999/900/1247/front_en.3.400.jpg'),
    ('pepsodent-90g', 'Pepsodent Ultra White', 'Perawatan', '90 g', 14500, 'CONTAIN',
     'https://images.openbeautyfacts.org/images/products/899/999/961/4300/front_id.3.400.jpg');

INSERT INTO products (sku, name, category, unit, price, kind) VALUES
    ('paket-sarapan', 'Paket Sarapan Keluarga', 'Sembako', '3 barang', 59500, 'BUNDLE');
INSERT INTO product_components (bundle_sku, component_sku, quantity) VALUES
    ('paket-sarapan', 'indomie-goreng-5', 1),
    ('paket-sarapan', 'telur-ayam-1kg', 1),
    ('paket-sarapan', 'susu-ultra-1l', 1);
