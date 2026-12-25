-- Who had which cash drawer, from opening to counting.

CREATE TABLE shifts (
    merchant_id    uuid NOT NULL,
    shift_id       uuid NOT NULL,
    register_id    uuid NOT NULL,
    store_id       uuid NOT NULL,
    opened_at      timestamptz NOT NULL,
    opened_by      text NOT NULL,
    float_cents    bigint NOT NULL
        CONSTRAINT shifts_float_not_negative CHECK (float_cents >= 0),
    closed_at      timestamptz,
    -- What should be in the drawer: the float, plus cash taken, minus cash paid out.
    expected_cents bigint,
    counted_cents  bigint,
    PRIMARY KEY (merchant_id, shift_id),
    FOREIGN KEY (merchant_id, register_id) REFERENCES registers,
    CONSTRAINT shifts_are_counted_when_closed CHECK (num_nonnulls(closed_at, expected_cents, counted_cents) IN (0, 3))
);
CREATE INDEX shifts_latest_first ON shifts (merchant_id, opened_at DESC, shift_id DESC);
CREATE INDEX shifts_by_register ON shifts (merchant_id, register_id);
CALL belongs_to_merchant('shifts');
GRANT SELECT, INSERT, UPDATE ON shifts TO pos_app;

CREATE TABLE cash_movements (
    merchant_id  uuid NOT NULL,
    register_id  uuid NOT NULL,
    seq          bigint NOT NULL,
    shift_id     uuid NOT NULL,
    cashier      text NOT NULL,
    -- Below zero when money left the drawer.
    amount_cents bigint NOT NULL
        CONSTRAINT cash_movements_amount_is_not_zero CHECK (amount_cents <> 0),
    reason       text NOT NULL,
    occurred_at  timestamptz NOT NULL,
    PRIMARY KEY (merchant_id, register_id, seq),
    FOREIGN KEY (merchant_id, register_id, seq) REFERENCES journal_entries
);
CREATE INDEX cash_movements_by_shift ON cash_movements (merchant_id, shift_id);
CALL belongs_to_merchant('cash_movements');
GRANT SELECT, INSERT ON cash_movements TO pos_app;
