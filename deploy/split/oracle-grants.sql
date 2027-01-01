-- Dijalankan sekali oleh image gvenzl/oracle-free. DBMS_LOCK dipakai untuk menyeri pekerjaan bernama (Dialect.lock).
ALTER SESSION SET CONTAINER = FREEPDB1;
GRANT EXECUTE ON SYS.DBMS_LOCK TO kiosq;
