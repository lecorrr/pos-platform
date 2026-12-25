-- The tills' journals, and the sales and refunds read from them.
--
-- journal_entries is the record of what happened, exactly as the tills told it. Everything else in this file could be
-- built again from it. The application may add entries but not change what they say.

CREATE TABLE journal_entries (
    merchant_id       uuid NOT NULL,
    register_id       uuid NOT NULL,
    seq               bigint NOT NULL
        CONSTRAINT journal_entries_seq_starts_at_one CHECK (seq > 0),
    -- Whatever the till wrote, known here or not.
    kind              text NOT NULL,
    -- By the clock of the till.
    occurred_at       timestamptz NOT NULL,
    received_at       timestamptz NOT NULL DEFAULT now(),
    content           jsonb NOT NULL,
    -- Tells a repeated entry from another one with the same number.
    content_hash      bytea NOT NULL
        CONSTRAINT journal_entries_content_is_hashed CHECK (octet_length(content_hash) = 32),
    -- Why the entry could not be used. NULL when it was.
    quarantine_reason text,
    PRIMARY KEY (merchant_id, register_id, seq),
    FOREIGN KEY (merchant_id, register_id) REFERENCES registers
);
CALL belongs_to_merchant('journal_entries');
GRANT SELECT, INSERT, UPDATE (quarantine_reason) ON journal_entries TO pos_app;

CREATE TABLE sales (
    merchant_id         uuid NOT NULL,
    sale_id             uuid NOT NULL,
    register_id         uuid NOT NULL,
    seq                 bigint NOT NULL,
    store_id            uuid NOT NULL,
    -- No foreign key: if the entry that opened the shift is in quarantine, its sales still count.
    shift_id            uuid NOT NULL,
    cashier             text NOT NULL,
    occurred_at         timestamptz NOT NULL,
    -- The day in the time zone of the store.
    business_date       date NOT NULL,
    price_book_version  bigint NOT NULL,
    member_id           uuid,
    net_cents           bigint NOT NULL
        CONSTRAINT sales_net_not_negative CHECK (net_cents >= 0),
    tax_cents           bigint NOT NULL
        CONSTRAINT sales_tax_not_negative CHECK (tax_cents >= 0),
    cash_rounding_cents bigint NOT NULL
        CONSTRAINT sales_cash_rounding_is_small CHECK (cash_rounding_cents BETWEEN -2 AND 2),
    receipt_token       text NOT NULL,
    PRIMARY KEY (merchant_id, sale_id),
    CONSTRAINT sales_one_per_journal_entry UNIQUE (merchant_id, register_id, seq),
    CONSTRAINT sales_receipt_token_once UNIQUE (merchant_id, receipt_token),
    FOREIGN KEY (merchant_id, register_id, seq) REFERENCES journal_entries,
    FOREIGN KEY (merchant_id, store_id) REFERENCES stores
);
-- The list in the back office and every report ask for a range of business days.
CREATE INDEX sales_by_day ON sales (merchant_id, business_date, occurred_at, sale_id);
CALL belongs_to_merchant('sales');
GRANT SELECT, INSERT ON sales TO pos_app;

CREATE TABLE sale_lines (
    merchant_id      uuid NOT NULL,
    sale_id          uuid NOT NULL,
    line_no          integer NOT NULL,
    product_id       uuid NOT NULL,
    -- As it was called when it was sold.
    product_name     text NOT NULL,
    tax_category     text NOT NULL,
    quantity         integer NOT NULL
        CONSTRAINT sale_lines_quantity_is_positive CHECK (quantity > 0),
    unit_price_cents bigint NOT NULL,
    promotion_id     uuid,
    promotion_cents  bigint NOT NULL,
    reward_cents     bigint NOT NULL,
    net_cents        bigint NOT NULL,
    tax_cents        bigint NOT NULL,
    PRIMARY KEY (merchant_id, sale_id, line_no),
    FOREIGN KEY (merchant_id, sale_id) REFERENCES sales,
    CONSTRAINT sale_lines_add_up CHECK (net_cents = unit_price_cents * quantity - promotion_cents - reward_cents),
    CONSTRAINT sale_lines_amounts_not_negative CHECK (least(promotion_cents, reward_cents, net_cents, tax_cents) >= 0)
);
CALL belongs_to_merchant('sale_lines');
GRANT SELECT, INSERT ON sale_lines TO pos_app;

CREATE TABLE sale_taxes (
    merchant_id     uuid NOT NULL,
    sale_id         uuid NOT NULL,
    tax_category    text NOT NULL,
    -- All jurisdictions together, at the price book version of the sale.
    rate_millionths integer NOT NULL,
    taxable_cents   bigint NOT NULL,
    tax_cents       bigint NOT NULL,
    PRIMARY KEY (merchant_id, sale_id, tax_category),
    FOREIGN KEY (merchant_id, sale_id) REFERENCES sales
);
CALL belongs_to_merchant('sale_taxes');
GRANT SELECT, INSERT ON sale_taxes TO pos_app;

CREATE TABLE refunds (
    merchant_id         uuid NOT NULL,
    refund_id           uuid NOT NULL,
    -- No foreign key: the refund may arrive before the sale, when the till that sold it is still offline.
    sale_id             uuid NOT NULL,
    register_id         uuid NOT NULL,
    seq                 bigint NOT NULL,
    store_id            uuid NOT NULL,
    shift_id            uuid NOT NULL,
    cashier             text NOT NULL,
    occurred_at         timestamptz NOT NULL,
    business_date       date NOT NULL,
    net_cents           bigint NOT NULL
        CONSTRAINT refunds_net_not_negative CHECK (net_cents >= 0),
    tax_cents           bigint NOT NULL
        CONSTRAINT refunds_tax_not_negative CHECK (tax_cents >= 0),
    cash_rounding_cents bigint NOT NULL
        CONSTRAINT refunds_cash_rounding_is_small CHECK (cash_rounding_cents BETWEEN -2 AND 2),
    receipt_token       text NOT NULL,
    PRIMARY KEY (merchant_id, refund_id),
    CONSTRAINT refunds_one_per_journal_entry UNIQUE (merchant_id, register_id, seq),
    CONSTRAINT refunds_receipt_token_once UNIQUE (merchant_id, receipt_token),
    FOREIGN KEY (merchant_id, register_id, seq) REFERENCES journal_entries,
    FOREIGN KEY (merchant_id, store_id) REFERENCES stores
);
CREATE INDEX refunds_by_sale ON refunds (merchant_id, sale_id);
CREATE INDEX refunds_by_day ON refunds (merchant_id, business_date);
CALL belongs_to_merchant('refunds');
GRANT SELECT, INSERT ON refunds TO pos_app;

CREATE TABLE refund_lines (
    merchant_id uuid NOT NULL,
    refund_id   uuid NOT NULL,
    -- The number of the line in the sale.
    line_no     integer NOT NULL,
    quantity    integer NOT NULL
        CONSTRAINT refund_lines_quantity_is_positive CHECK (quantity > 0),
    net_cents   bigint NOT NULL,
    tax_cents   bigint NOT NULL,
    PRIMARY KEY (merchant_id, refund_id, line_no),
    FOREIGN KEY (merchant_id, refund_id) REFERENCES refunds,
    CONSTRAINT refund_lines_amounts_not_negative CHECK (least(net_cents, tax_cents) >= 0)
);
CALL belongs_to_merchant('refund_lines');
GRANT SELECT, INSERT ON refund_lines TO pos_app;

-- Money in and out. The till never sees a card number, so there is none to store.
CREATE TABLE tenders (
    merchant_id   uuid NOT NULL,
    register_id   uuid NOT NULL,
    seq           bigint NOT NULL,
    tender_no     integer NOT NULL,
    sale_id       uuid,
    refund_id     uuid,
    store_id      uuid NOT NULL,
    shift_id      uuid NOT NULL,
    occurred_at   timestamptz NOT NULL,
    business_date date NOT NULL,
    kind          text NOT NULL
        CONSTRAINT tenders_kind_is_known CHECK (kind IN ('CASH', 'CARD')),
    -- Below zero when it was paid back.
    amount_cents  bigint NOT NULL
        CONSTRAINT tenders_amount_is_not_zero CHECK (amount_cents <> 0),
    processor_ref text,
    card_brand    text,
    card_last4    text,
    PRIMARY KEY (merchant_id, register_id, seq, tender_no),
    FOREIGN KEY (merchant_id, register_id, seq) REFERENCES journal_entries,
    CONSTRAINT tenders_pay_for_a_sale_or_a_refund CHECK (num_nonnulls(sale_id, refund_id) = 1),
    CONSTRAINT tenders_card_details_belong_to_cards
        CHECK (num_nonnulls(processor_ref, card_brand, card_last4) = CASE kind WHEN 'CARD' THEN 3 ELSE 0 END),
    -- One payment at the terminal pays for one thing.
    CONSTRAINT tenders_processor_ref_once UNIQUE (merchant_id, processor_ref)
);
CREATE INDEX tenders_by_sale ON tenders (merchant_id, sale_id) WHERE sale_id IS NOT NULL;
CREATE INDEX tenders_by_shift ON tenders (merchant_id, shift_id);
CREATE INDEX tenders_by_day ON tenders (merchant_id, business_date);
CALL belongs_to_merchant('tenders');
GRANT SELECT, INSERT ON tenders TO pos_app;
