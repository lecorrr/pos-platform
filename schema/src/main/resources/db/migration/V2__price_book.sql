-- Products, promotions and taxes, with their whole history.
--
-- A till sells offline with the price book it has, which may be days old. To check its sales, the server needs the
-- prices as they were at that version. So a row is valid for a range of versions, and a change closes the old row and
-- adds a new one. PostgreSQL itself refuses two rows for one product at the same version.

CREATE TABLE tax_categories (
    merchant_id uuid NOT NULL REFERENCES merchants,
    name        text NOT NULL
        CONSTRAINT tax_categories_name_is_a_slug CHECK (name ~ '^[a-z][a-z0-9-]{0,39}$'),
    PRIMARY KEY (merchant_id, name)
);
CALL belongs_to_merchant('tax_categories');
GRANT SELECT, INSERT ON tax_categories TO pos_app;

CREATE TABLE products (
    merchant_id  uuid NOT NULL,
    product_id   uuid NOT NULL,
    versions     int8range NOT NULL
        CONSTRAINT products_versions_not_empty CHECK (NOT isempty(versions)),
    sku          text NOT NULL,
    barcode      text,
    name         text NOT NULL,
    tax_category text NOT NULL,
    price_cents  bigint NOT NULL
        CONSTRAINT products_price_in_range CHECK (price_cents BETWEEN 0 AND 100000000),
    PRIMARY KEY (merchant_id, product_id, versions WITHOUT OVERLAPS),
    CONSTRAINT products_sku_names_one_product UNIQUE (merchant_id, sku, versions WITHOUT OVERLAPS),
    CONSTRAINT products_barcode_names_one_product UNIQUE (merchant_id, barcode, versions WITHOUT OVERLAPS),
    FOREIGN KEY (merchant_id, tax_category) REFERENCES tax_categories
);
-- The back office lists what is sold now, by name.
CREATE INDEX products_on_sale_by_name ON products (merchant_id, name, product_id) WHERE upper_inf(versions);
CALL belongs_to_merchant('products');
GRANT SELECT, INSERT, UPDATE ON products TO pos_app;

CREATE TABLE promotions (
    merchant_id       uuid NOT NULL,
    promotion_id      uuid NOT NULL,
    versions          int8range NOT NULL
        CONSTRAINT promotions_versions_not_empty CHECK (NOT isempty(versions)),
    product_id        uuid NOT NULL,
    name              text NOT NULL,
    kind              text NOT NULL,
    rate_millionths   integer,
    group_size        integer,
    group_price_cents bigint,
    PRIMARY KEY (merchant_id, promotion_id, versions WITHOUT OVERLAPS),
    -- The product has to exist for as long as the promotion runs. Checked at the end of the transaction, because a new
    -- price closes one product row before it adds the next.
    CONSTRAINT promotions_product_is_sold_all_the_time
        FOREIGN KEY (merchant_id, product_id, PERIOD versions) REFERENCES products (merchant_id, product_id, PERIOD versions)
        DEFERRABLE INITIALLY DEFERRED,
    CONSTRAINT promotions_have_the_fields_of_their_kind CHECK (
        CASE kind
            WHEN 'PERCENT_OFF' THEN
                rate_millionths BETWEEN 1 AND 1000000 AND num_nonnulls(rate_millionths, group_size, group_price_cents) = 1
            WHEN 'MULTI_BUY' THEN
                group_size >= 2 AND group_price_cents >= 0 AND num_nonnulls(rate_millionths, group_size, group_price_cents) = 2
            ELSE false
        END)
);
CALL belongs_to_merchant('promotions');
GRANT SELECT, INSERT, UPDATE ON promotions TO pos_app;

-- One row per jurisdiction: the state, the county, the city, a transit district. A category without rows is exempt.
CREATE TABLE tax_rates (
    merchant_id     uuid NOT NULL,
    store_id        uuid NOT NULL,
    tax_category    text NOT NULL,
    jurisdiction    text NOT NULL,
    versions        int8range NOT NULL
        CONSTRAINT tax_rates_versions_not_empty CHECK (NOT isempty(versions)),
    rate_millionths integer NOT NULL
        CONSTRAINT tax_rates_rate_in_range CHECK (rate_millionths BETWEEN 1 AND 300000),
    PRIMARY KEY (merchant_id, store_id, tax_category, jurisdiction, versions WITHOUT OVERLAPS),
    FOREIGN KEY (merchant_id, store_id) REFERENCES stores,
    FOREIGN KEY (merchant_id, tax_category) REFERENCES tax_categories
);
CALL belongs_to_merchant('tax_rates');
GRANT SELECT, INSERT, UPDATE ON tax_rates TO pos_app;
