-- What the card processor says it paid, and everything that does not add up.

CREATE TABLE settlements (
    merchant_id   uuid NOT NULL REFERENCES merchants,
    settlement_id uuid NOT NULL DEFAULT uuidv7(),
    file_name     text NOT NULL,
    uploaded_by   uuid NOT NULL,
    uploaded_at   timestamptz NOT NULL DEFAULT now(),
    state         text NOT NULL DEFAULT 'WAITING'
        CONSTRAINT settlements_state_is_known CHECK (state IN ('WAITING', 'IMPORTED', 'REJECTED')),
    rejection     text,
    content_hash  bytea,
    settled_on    date,
    payments      integer,
    gross_cents   bigint,
    fee_cents     bigint,
    PRIMARY KEY (merchant_id, settlement_id),
    FOREIGN KEY (merchant_id, uploaded_by) REFERENCES users,
    CONSTRAINT settlements_have_the_fields_of_their_state CHECK (
        CASE state
            WHEN 'WAITING' THEN num_nonnulls(rejection, content_hash, settled_on, payments, gross_cents, fee_cents) = 0
            WHEN 'REJECTED' THEN rejection IS NOT NULL AND num_nonnulls(settled_on, payments, gross_cents, fee_cents) = 0
            WHEN 'IMPORTED' THEN rejection IS NULL AND num_nonnulls(content_hash, settled_on, payments, gross_cents, fee_cents) = 5
        END)
);
-- The same file does not count twice, whatever it is called.
CREATE UNIQUE INDEX settlements_file_once ON settlements (merchant_id, content_hash) WHERE state = 'IMPORTED';
CALL belongs_to_merchant('settlements');
GRANT SELECT, INSERT, UPDATE ON settlements TO pos_app;

CREATE TABLE settled_payments (
    merchant_id   uuid NOT NULL,
    processor_ref text NOT NULL,
    settlement_id uuid NOT NULL,
    -- Below zero for a refund.
    amount_cents  bigint NOT NULL,
    fee_cents     bigint NOT NULL,
    PRIMARY KEY (merchant_id, processor_ref),
    FOREIGN KEY (merchant_id, settlement_id) REFERENCES settlements
);
CREATE INDEX settled_payments_by_settlement ON settled_payments (merchant_id, settlement_id);
CALL belongs_to_merchant('settled_payments');
GRANT SELECT, INSERT ON settled_payments TO pos_app;

CREATE TABLE discrepancies (
    merchant_id    uuid NOT NULL REFERENCES merchants,
    discrepancy_id uuid NOT NULL DEFAULT uuidv7(),
    kind           text NOT NULL
        CONSTRAINT discrepancies_kind_is_known CHECK (kind IN (
            'QUARANTINED_ENTRY', 'PRICE_DIFFERS', 'REWARD_WITHOUT_POINTS', 'REFUND_WITHOUT_SALE', 'REFUND_TOO_LARGE',
            'DRAWER_DIFFERS', 'PAID_WITHOUT_SALE', 'CARD_AMOUNT_DIFFERS', 'NOT_SETTLED')),
    -- What it is about: the id of a sale, a refund or a shift, a card reference, or register and entry number.
    subject        text NOT NULL,
    detail         text NOT NULL,
    store_id       uuid,
    register_id    uuid,
    sale_id        uuid,
    expected_cents bigint,
    actual_cents   bigint,
    found_at       timestamptz NOT NULL DEFAULT now(),
    closed_at      timestamptz,
    -- NULL when it resolved itself, for example because the missing sale arrived.
    closed_by      uuid,
    closing_note   text,
    PRIMARY KEY (merchant_id, discrepancy_id),
    CONSTRAINT discrepancies_are_found_once UNIQUE (merchant_id, kind, subject),
    FOREIGN KEY (merchant_id, closed_by) REFERENCES users,
    CONSTRAINT discrepancies_closing_has_a_note CHECK ((closed_at IS NULL) = (closing_note IS NULL)),
    CONSTRAINT discrepancies_open_ones_have_no_closer CHECK (closed_at IS NOT NULL OR closed_by IS NULL)
);
CREATE INDEX discrepancies_open ON discrepancies (merchant_id, discrepancy_id) WHERE closed_at IS NULL;
CALL belongs_to_merchant('discrepancies');
GRANT SELECT, INSERT, UPDATE ON discrepancies TO pos_app;
