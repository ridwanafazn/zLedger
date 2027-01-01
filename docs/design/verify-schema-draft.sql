-- Fungsi khusus uji: meniru langkah database dari alur di 08_EXPANSION_DESIGN.md.
CREATE TABLE t_log (kind TEXT, ref TEXT, at BIGINT GENERATED ALWAYS AS IDENTITY);
CREATE SEQUENCE t_order_seq;

-- p_skus dikunci sesuai urutan array; aplikasi wajib mengurutkannya dulu.
CREATE FUNCTION t_reserve(p_loc UUID, p_skus TEXT[]) RETURNS BOOLEAN AS $$
DECLARE o UUID; i UUID; s TEXT; n INT := 0; num BIGINT := nextval('t_order_seq');
BEGIN
    INSERT INTO orders (order_number, owner_id, location_id, fulfillment, subtotal, total,
                        idempotency_key, request_hash, expires_at)
    VALUES ('T-' || num, 'cust-' || num, p_loc, 'PICKUP', 10000 * cardinality(p_skus),
            10000 * cardinality(p_skus), 'k-' || num, 'h', now() + interval '15 minutes')
    RETURNING id INTO o;
    FOREACH s IN ARRAY p_skus LOOP
        n := n + 1;
        UPDATE stock_balances SET reserved = reserved + 1, updated_at = now()
         WHERE location_id = p_loc AND sku = s AND on_hand - reserved >= 1;
        IF NOT FOUND THEN RAISE EXCEPTION 'STOCK_INSUFFICIENT'; END IF;
        INSERT INTO order_items (order_id, line_no, sku, product_name, unit_price, quantity)
        VALUES (o, n, s, s, 10000, 1) RETURNING id INTO i;
        INSERT INTO stock_reservations (order_id, order_item_id, location_id, sku, quantity)
        VALUES (o, i, p_loc, s, 1);
    END LOOP;
    INSERT INTO t_log (kind, ref) VALUES ('reserved', o::text);
    RETURN TRUE;
EXCEPTION WHEN raise_exception THEN
    INSERT INTO t_log (kind, ref) VALUES ('rejected', num::text);
    RETURN FALSE;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION t_pay(p_no TEXT) RETURNS VOID AS $$
DECLARE o orders; j UUID; c UUID; m UUID;
BEGIN
    SELECT * INTO o FROM orders WHERE order_number = p_no FOR UPDATE;
    IF NOT FOUND OR o.status <> 'PENDING_PAYMENT' THEN RETURN; END IF;
    UPDATE stock_reservations SET status = 'COMMITTED' WHERE order_id = o.id AND status = 'ACTIVE';
    SELECT id INTO c FROM accounts WHERE owner_id = 'pembeli' AND currency = 'IDR';
    SELECT id INTO m FROM accounts WHERE owner_id = 'merch-001' AND currency = 'IDR';
    PERFORM 1 FROM accounts WHERE id IN (c, m) ORDER BY id FOR UPDATE;
    INSERT INTO journal_transactions (idempotency_key, reference_type)
    VALUES ('ORDER-PAY-' || o.id, 'PAYMENT') RETURNING id INTO j;
    INSERT INTO ledger_entries (transaction_id, account_id, entry_type, amount)
    VALUES (j, c, 'DEBIT', o.total), (j, m, 'CREDIT', o.total);
    UPDATE accounts SET balance = balance - o.total WHERE id = c;
    UPDATE accounts SET balance = balance + o.total WHERE id = m;
    UPDATE orders SET status = 'PAID', paid_idr = total, payment_transaction_id = j WHERE id = o.id;
    INSERT INTO t_log (kind, ref) VALUES ('paid', p_no);
END $$ LANGUAGE plpgsql;

CREATE FUNCTION t_expire(p_no TEXT) RETURNS VOID AS $$
DECLARE o orders; r RECORD;
BEGIN
    SELECT * INTO o FROM orders WHERE order_number = p_no FOR UPDATE;
    IF NOT FOUND OR o.status <> 'PENDING_PAYMENT' THEN RETURN; END IF;
    FOR r IN SELECT * FROM stock_reservations WHERE order_id = o.id ORDER BY sku LOOP
        UPDATE stock_balances SET reserved = reserved - r.quantity
         WHERE location_id = r.location_id AND sku = r.sku;
        UPDATE stock_reservations SET status = 'RELEASED', released_quantity = quantity WHERE id = r.id;
    END LOOP;
    UPDATE orders SET status = 'EXPIRED' WHERE id = o.id;
    INSERT INTO t_log (kind, ref) VALUES ('expired', p_no);
END $$ LANGUAGE plpgsql;

CREATE FUNCTION t_fulfill(p_order UUID) RETURNS VOID AS $$
DECLARE r RECORD; b INT;
BEGIN
    PERFORM 1 FROM orders WHERE id = p_order FOR UPDATE;
    FOR r IN SELECT * FROM stock_reservations WHERE order_id = p_order AND status = 'COMMITTED' ORDER BY sku LOOP
        UPDATE stock_balances SET on_hand = on_hand - r.quantity, reserved = reserved - r.quantity
         WHERE location_id = r.location_id AND sku = r.sku RETURNING on_hand INTO b;
        INSERT INTO stock_movements (location_id, sku, movement_type, quantity_delta, balance_after,
                                     source_type, source_id, source_line, actor)
        VALUES (r.location_id, r.sku, 'SALE', -r.quantity, b, 'ORDER', p_order::text, r.order_item_id::text, 'uji');
        UPDATE stock_reservations SET status = 'FULFILLED' WHERE id = r.id;
    END LOOP;
    UPDATE orders SET status = 'COMPLETED' WHERE id = p_order;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION t_relay() RETURNS VOID AS $$
DECLARE e RECORD;
BEGIN
    FOR e IN SELECT x.id, x.event_key, x.seq FROM outbox_events x
              WHERE x.status = 'PENDING'
                AND NOT EXISTS (SELECT 1 FROM outbox_events p WHERE p.event_key = x.event_key
                                   AND p.seq < x.seq AND p.status <> 'PUBLISHED')
              ORDER BY x.seq LIMIT 5 FOR UPDATE OF x SKIP LOCKED LOOP
        INSERT INTO t_log (kind, ref) VALUES ('sent:' || e.event_key, e.seq::text);
        UPDATE outbox_events SET status = 'PUBLISHED', published_at = now() WHERE id = e.id;
    END LOOP;
END $$ LANGUAGE plpgsql;

CREATE FUNCTION t_check(p_name TEXT, p_ok BOOLEAN, p_detail TEXT DEFAULT '') RETURNS TEXT AS $$
BEGIN
    IF p_ok IS NOT TRUE THEN RAISE EXCEPTION 'GAGAL: % %', p_name, p_detail; END IF;
    RETURN 'OK    ' || p_name || CASE WHEN p_detail = '' THEN '' ELSE ' (' || p_detail || ')' END;
END $$ LANGUAGE plpgsql;

-- Harus ditolak database.
CREATE FUNCTION t_rejects(p_name TEXT, p_sql TEXT) RETURNS TEXT AS $$
BEGIN
    BEGIN
        EXECUTE p_sql;
    EXCEPTION WHEN check_violation OR unique_violation OR foreign_key_violation OR raise_exception THEN
        RETURN 'OK    ditolak: ' || p_name;
    END;
    RAISE EXCEPTION 'GAGAL: % diterima database', p_name;
END $$ LANGUAGE plpgsql;

-- Saldo stok = jumlah pergerakan, dan reserved = jumlah reservasi yang masih terbuka.
CREATE VIEW t_stock_variance AS
SELECT b.location_id, b.sku
  FROM stock_balances b
 WHERE b.on_hand <> (SELECT COALESCE(SUM(m.quantity_delta), 0) FROM stock_movements m
                      WHERE m.location_id = b.location_id AND m.sku = b.sku)
    OR b.reserved <> (SELECT COALESCE(SUM(r.quantity - r.released_quantity), 0) FROM stock_reservations r
                       WHERE r.location_id = b.location_id AND r.sku = b.sku
                         AND r.status IN ('ACTIVE', 'COMMITTED'));

-- Rumus refund kumulatif: 2.000 pesanan acak, refund satu barang demi satu barang.
CREATE FUNCTION t_refund_property() RETURNS TEXT AS $$
DECLARE price NUMERIC[]; qty INT[]; disc NUMERIC[]; back INT[]; k INT; n INT; steps INT := 0;
        sub NUMERIC; d NUMERIC; rest NUMERIC; total NUMERIC; pts NUMERIC; idr NUMERIC; c NUMERIC;
        subsidy NUMERIC; cp NUMERIC; ci NUMERIC; lp NUMERIC; li NUMERIC; ls NUMERIC; lr NUMERIC; rv NUMERIC;
BEGIN
    FOR t IN 1..2000 LOOP
        n := 1 + floor(random() * 4); price := '{}'; qty := '{}'; disc := '{}'; back := '{}'; sub := 0;
        FOR x IN 1..n LOOP
            price := price || (1 + floor(random() * 99999))::numeric;
            qty := qty || (1 + floor(random() * 7))::int; back := back || 0;
            sub := sub + price[x] * qty[x];
        END LOOP;
        d := floor(random() * sub); rest := d;
        FOR x IN 1..n LOOP
            disc := disc || floor(d * price[x] * qty[x] / sub); rest := rest - disc[x];
        END LOOP;
        FOR x IN 1..n LOOP            -- sisa pembulatan, tidak melebihi nilai baris
            c := LEAST(rest, price[x] * qty[x] - disc[x]); disc[x] := disc[x] + c; rest := rest - c;
        END LOOP;
        total := sub - d; pts := floor(random() * (total + 1)); idr := total - pts;
        lp := 0; li := 0; ls := 0; lr := 0;
        WHILE EXISTS (SELECT 1 FROM generate_series(1, n) g WHERE back[g] < qty[g]) LOOP
            SELECT g INTO k FROM generate_series(1, n) g WHERE back[g] < qty[g] ORDER BY random() LIMIT 1;
            back[k] := back[k] + 1; c := 0; subsidy := 0;
            FOR x IN 1..n LOOP
                subsidy := subsidy + floor(disc[x] * back[x] / qty[x]);
                c := c + price[x] * back[x] - floor(disc[x] * back[x] / qty[x]);
            END LOOP;
            cp := floor(pts * c / total); ci := c - cp;
            rv := floor(idr / 1000) - floor((idr - ci) / 1000);
            IF cp < lp OR ci < li OR subsidy < ls OR rv < lr OR ci > idr OR cp > pts THEN
                RAISE EXCEPTION 'GAGAL: refund mundur atau berlebih';
            END IF;
            lp := cp; li := ci; ls := subsidy; lr := rv; steps := steps + 1;
        END LOOP;
        IF lp <> pts OR li <> idr OR ls <> d OR lr <> floor(idr / 1000) THEN
            RAISE EXCEPTION 'GAGAL: refund penuh tidak sama dengan pembayaran';
        END IF;
    END LOOP;
    RETURN 'OK    refund bertahap = pembayaran awal (2000 pesanan, ' || steps || ' langkah)';
END $$ LANGUAGE plpgsql;
