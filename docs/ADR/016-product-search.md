# ADR-016: Elasticsearch sebagai Salinan

- **Status:** Diterima (F5.5)
- **Tanggal:** 2026-12-30
- **Konteks:** Pencarian `ILIKE` hanya menemukan potongan teks yang persis sama. "bersa pandan" tidak menemukan beras.

## Keputusan
- Elasticsearch hanya mencari SKU. Nama, harga, dan status yang ditampilkan tetap dibaca dari PostgreSQL.
- Perubahan produk ditulis ke outbox, dikirim ke `catalog-events`, lalu diindeks. Versi produk menjadi versi dokumen, jadi event yang
  terlambat atau berulang tidak menimpa yang baru.
- `POST /admin/search/rebuild` mengisi indeks baru, memindahkan alias dalam satu langkah, lalu mengulang produk yang berubah selama
  penyalinan. Pencarian tidak pernah berhenti.
- Bila Elasticsearch gagal menjawab, PostgreSQL yang menjawab selama 15 detik berikutnya sebelum dicoba lagi.
- Opsional: tanpa `SEARCH_ENABLED=true`, tidak ada yang berubah.

## Alasan
- Indeks yang tertinggal beberapa detik hanya memengaruhi urutan hasil, tidak pernah harga yang dibayar.
- Salinan yang bisa dibangun ulang tidak perlu dibackup.

## Konsekuensi
- Produk yang baru dihentikan langsung hilang dari hasil, tetapi jumlah totalnya bisa lebih besar satu selama beberapa detik.
- Aturan cocoknya berbeda antara Elasticsearch dan cadangannya, jadi hasil pencarian bisa berubah saat Elasticsearch mati.
- Pencarian barang di layar stok tetap memakai PostgreSQL.
