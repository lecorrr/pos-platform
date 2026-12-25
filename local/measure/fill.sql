-- A year of business, to measure on: one merchant with five stores and a thousand sales a day, and beside it a hundred
-- small ones with ten sales a day each. Rows arrive in the order in which things happened, as they do in life, so the
-- sales of one merchant lie scattered between those of all the others.

\set ON_ERROR_STOP on
\timing off
-- As a superuser, without checking foreign keys: everything below refers to rows from this same file.
SET session_replication_role = replica;
SET synchronous_commit = off;
SET work_mem = '256MB';
SET maintenance_work_mem = '512MB';
SELECT setseed(0.42) \g /dev/null

CREATE FUNCTION pg_temp.id(kind text, number bigint) RETURNS uuid
    LANGUAGE sql IMMUTABLE RETURN md5(kind || number)::uuid;

CREATE TEMP TABLE shops AS
SELECT merchant, pg_temp.id('merchant', merchant) AS merchant_id, merchant * 10 + store AS store,
       pg_temp.id('store', merchant * 10 + store) AS store_id,
       CASE merchant WHEN 0 THEN 200 ELSE 10 END AS sales_a_day,
       CASE merchant WHEN 0 THEN 2000 ELSE 200 END AS products
FROM generate_series(0, 100) merchant, generate_series(0, 4) store
WHERE merchant = 0 OR store = 0;

INSERT INTO merchants (merchant_id, name)
SELECT DISTINCT merchant_id, CASE merchant WHEN 0 THEN 'Corner Coffee' ELSE 'Shop ' || merchant END FROM shops;

-- The owner of the large one, who has not chosen a password yet. The invitation is the letter m, 43 times.
INSERT INTO users (merchant_id, user_id, email, name, role)
VALUES (pg_temp.id('merchant', 0), pg_temp.id('user', 0), 'ada@example.com', 'Ada Byron', 'OWNER');
INSERT INTO invitations (token_hash, merchant_id, user_id, expires_at)
VALUES (sha256(repeat('m', 43)::bytea), pg_temp.id('merchant', 0), pg_temp.id('user', 0), now() + interval '1 day');

INSERT INTO stores (merchant_id, store_id, name, address, time_zone, cash_rounding)
SELECT merchant_id, store_id, 'Store ' || store, store || ' Main Street', 'America/Chicago', 'NONE' FROM shops;

INSERT INTO registers (merchant_id, register_id, store_id, name)
SELECT merchant_id, pg_temp.id('register', store * 2 + till), store_id, 'Till ' || till FROM shops, generate_series(0, 1) till;

INSERT INTO tax_categories (merchant_id, name)
SELECT DISTINCT merchant_id, category FROM shops, unnest(ARRAY['general', 'food']) category;
INSERT INTO tax_rates (merchant_id, store_id, tax_category, jurisdiction, versions, rate_millionths)
SELECT merchant_id, store_id, category, jurisdiction, '[1,)', rate
FROM shops, (VALUES ('general', 'Illinois', 62500), ('general', 'Cook County', 17500), ('general', 'Chicago', 12500),
                    ('food', 'Illinois', 10000)) rates (category, jurisdiction, rate);

INSERT INTO products (merchant_id, product_id, versions, sku, name, tax_category, price_cents)
SELECT merchant_id, pg_temp.id('product', merchant * 10000 + number), '[1,)', 'SKU-' || number, 'Product ' || number,
       CASE WHEN number % 3 = 0 THEN 'general' ELSE 'food' END, 100 + (number * 37) % 2400
FROM (SELECT DISTINCT merchant, merchant_id, products FROM shops) m, generate_series(1, products) number;

-- What was sold, before it goes into the tables. Some products sell much better than others.
CREATE TEMP TABLE made AS
SELECT merchant, merchant_id, store_id, register_id, products, occurred_at,
       (occurred_at AT TIME ZONE 'America/Chicago')::date AS business_date,
       row_number() OVER (PARTITION BY register_id ORDER BY occurred_at) AS seq,
       uuidv7(occurred_at - now()) AS sale_id, 1 + floor(random() * 5)::int AS lines
FROM (
    SELECT merchant, merchant_id, store_id, products,
           pg_temp.id('register', store * 2 + floor(random() * 2)::int) AS register_id,
           ((current_date - day)::timestamp + interval '7 hours' + random() * interval '14 hours')
               AT TIME ZONE 'America/Chicago' AS occurred_at
    FROM shops, generate_series(1, 365) day, generate_series(1, sales_a_day)
) sold;

CREATE TEMP TABLE made_lines AS
SELECT made.*, 'SKU-' || number AS sku, pg_temp.id('product', merchant * 10000 + number) AS product_id,
       1 + floor(random() * 3)::int AS quantity,
       CASE WHEN number % 3 = 0 THEN 'general' ELSE 'food' END AS tax_category, 100 + (number * 37) % 2400 AS price
FROM (
    SELECT made.*, line_no, 1 + floor(products * power(random(), 3))::int AS number
    FROM made, generate_series(1, lines) line_no
) made;

CREATE TEMP TABLE made_sales AS
SELECT merchant_id, sale_id, register_id, seq, store_id, occurred_at, business_date,
       sum(price * quantity) AS net,
       sum(price * quantity) FILTER (WHERE tax_category = 'general') AS general,
       sum(price * quantity) FILTER (WHERE tax_category = 'food') AS food,
       jsonb_agg(jsonb_build_object('lineNo', line_no, 'productId', product_id, 'quantity', quantity,
                                    'unitPriceCents', price, 'netCents', price * quantity)) AS lines
FROM made_lines GROUP BY 1, 2, 3, 4, 5, 6, 7;
ALTER TABLE made_sales ADD general_tax bigint, ADD food_tax bigint;
UPDATE made_sales SET general_tax = round(coalesce(general, 0) * 0.0925), food_tax = round(coalesce(food, 0) * 0.01);

INSERT INTO journal_entries (merchant_id, register_id, seq, kind, occurred_at, received_at, content, content_hash)
SELECT merchant_id, register_id, seq, 'SaleCompleted', occurred_at, occurred_at,
       jsonb_build_object('saleId', sale_id, 'cashier', 'Grace', 'lines', lines, 'priceBookVersion', 1),
       sha256(sale_id::text::bytea)
FROM made_sales ORDER BY occurred_at;

INSERT INTO sales (merchant_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at, business_date,
                   price_book_version, net_cents, tax_cents, cash_rounding_cents, receipt_token)
SELECT merchant_id, sale_id, register_id, seq, store_id, md5(register_id::text || business_date)::uuid, 'Grace',
       occurred_at, business_date, 1, net, general_tax + food_tax, 0, md5(sale_id::text)
FROM made_sales ORDER BY occurred_at;

INSERT INTO sale_lines (merchant_id, sale_id, line_no, product_id, product_name, tax_category, quantity,
                        unit_price_cents, promotion_cents, reward_cents, net_cents, tax_cents)
SELECT merchant_id, sale_id, line_no, product_id, sku, tax_category, quantity, price, 0, 0, price * quantity,
       round(price * quantity * CASE tax_category WHEN 'general' THEN 0.0925 ELSE 0.01 END)
FROM made_lines ORDER BY occurred_at, sale_id, line_no;

INSERT INTO sale_taxes (merchant_id, sale_id, tax_category, rate_millionths, taxable_cents, tax_cents)
SELECT merchant_id, sale_id, category, rate, taxable, tax
FROM made_sales, LATERAL (VALUES ('general', 92500, general, general_tax), ('food', 10000, food, food_tax))
    taxes (category, rate, taxable, tax)
WHERE taxable IS NOT NULL ORDER BY occurred_at, sale_id;

INSERT INTO tenders (merchant_id, register_id, seq, tender_no, sale_id, store_id, shift_id, occurred_at, business_date,
                     kind, amount_cents, processor_ref, card_brand, card_last4)
SELECT merchant_id, register_id, seq, 1, sale_id, store_id, md5(register_id::text || business_date)::uuid, occurred_at,
       business_date, kind, net + general_tax + food_tax, CASE kind WHEN 'CARD' THEN 'ref-' || sale_id END,
       CASE kind WHEN 'CARD' THEN 'Visa' END, CASE kind WHEN 'CARD' THEN '4242' END
FROM (SELECT *, CASE WHEN random() < 0.8 THEN 'CARD' ELSE 'CASH' END AS kind FROM made_sales) paid
ORDER BY occurred_at;

-- One in fifty sales comes back the next day, all of its first line.
INSERT INTO refunds (merchant_id, refund_id, sale_id, register_id, seq, store_id, shift_id, cashier, occurred_at,
                     business_date, net_cents, tax_cents, cash_rounding_cents, receipt_token)
SELECT merchant_id, md5('refund' || sale_id)::uuid, sale_id, register_id, 1000000 + seq, store_id,
       md5(register_id::text || business_date)::uuid, 'Grace', occurred_at + interval '1 day', business_date + 1,
       price * quantity, round(price * quantity * CASE tax_category WHEN 'general' THEN 0.0925 ELSE 0.01 END), 0,
       md5('refund' || sale_id)
FROM made_lines WHERE line_no = 1 AND seq % 50 = 0 AND business_date < current_date - 1 ORDER BY occurred_at;
INSERT INTO refund_lines (merchant_id, refund_id, line_no, quantity, net_cents, tax_cents)
SELECT merchant_id, refund_id, line_no, quantity, sale_lines.net_cents, sale_lines.tax_cents
FROM refunds JOIN sale_lines USING (merchant_id, sale_id) WHERE line_no = 1;
INSERT INTO tenders (merchant_id, register_id, seq, tender_no, refund_id, store_id, shift_id, occurred_at, business_date,
                     kind, amount_cents)
SELECT merchant_id, register_id, seq, 1, refund_id, store_id, shift_id, occurred_at, business_date, 'CASH',
       -net_cents - tax_cents
FROM refunds ORDER BY occurred_at;

-- The processor pays out each day in one file, two days later.
INSERT INTO settlements (merchant_id, settlement_id, file_name, uploaded_by, uploaded_at, state, content_hash,
                         settled_on, payments, gross_cents, fee_cents)
SELECT merchant_id, uuidv7(business_date + 2 - now()), business_date || '.csv', pg_temp.id('user', 0),
       business_date + 2, 'IMPORTED', sha256((merchant_id::text || business_date)::bytea), business_date + 2, count(*),
       sum(amount_cents), sum(10 + amount_cents * 26 / 1000)
FROM tenders WHERE kind = 'CARD' AND business_date < current_date - 2 GROUP BY merchant_id, business_date;
INSERT INTO settled_payments (merchant_id, processor_ref, settlement_id, amount_cents, fee_cents)
SELECT merchant_id, processor_ref, settlement_id, amount_cents, 10 + amount_cents * 26 / 1000
FROM tenders JOIN settlements USING (merchant_id) WHERE kind = 'CARD' AND settled_on = business_date + 2
ORDER BY occurred_at;

-- What autovacuum has done long ago in a database that has been running for a year.
VACUUM (ANALYZE);

SELECT relname AS "table", to_char(n_live_tup, 'FM999,999,999') AS "rows",
       pg_size_pretty(pg_total_relation_size(relid)) AS "size with indexes"
FROM pg_stat_user_tables WHERE schemaname = 'public' AND n_live_tup > 100000 ORDER BY pg_total_relation_size(relid) DESC;

-- A sign for local/reports.sh that everything is there.
CREATE TABLE measured_year ();
