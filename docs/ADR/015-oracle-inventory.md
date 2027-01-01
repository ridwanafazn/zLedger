# ADR-015: Inventory di Oracle atau PostgreSQL

- **Status:** Diterima (F5.6)
- **Tanggal:** 2026-12-30
- **Konteks:** Service inventory harus bisa berjalan di Oracle, sedangkan mode satu proses tetap di PostgreSQL.

## Keputusan
- Satu set kueri untuk keduanya, ditulis dengan SQL yang diterima kedua database. Yang benar-benar berbeda hanya empat dan ada di
  `Dialect`: sisipkan-bila-belum-ada, kunci bernama, kunci bernama berbagi, dan ubah teks menjadi id.
- Skemanya terpisah: `db/inventory/postgresql` dan `db/inventory/oracle`.
- UUID disimpan sebagai `RAW(16)`. `OracleDataSource` menerjemahkannya di batas JDBC, jadi kueri tetap memakai `UUID`.
- Ledger tetap PostgreSQL (ADR-011).

## Padanan

| PostgreSQL | Oracle |
|---|---|
| `ON CONFLICT DO NOTHING` | hint `IGNORE_ROW_ON_DUPKEY_INDEX` |
| Partial unique index | Unique index atas `CASE WHEN … END`; baris `NULL` tidak diindeks |
| `pg_advisory_xact_lock` | `DBMS_LOCK.REQUEST` dengan `release_on_commit` |
| `BOOLEAN` | `NUMBER(1)` |
| `UUID` | `RAW(16)` |

## Alasan
- Dua repository per tabel berarti setiap perubahan aturan stok ditulis dan diuji dua kali.
- JPA tidak dipakai di modul ini sejak F2; kuncinya eksplisit dan terbaca di SQL.

## Konsekuensi
- User Oracle perlu `GRANT EXECUTE ON SYS.DBMS_LOCK`.
- Oracle menyimpan teks kosong sebagai `NULL`; kolom catatan harus menerima keduanya.
- Uji mode terpisah dijalankan dua kali, sekali untuk tiap database.
