-- Who trades here, and who may use the system.
--
-- Every table that belongs to a merchant starts its primary key with merchant_id and has row-level security, so a
-- query that forgets the merchant finds nothing instead of everybody's data. Not under row-level security are the
-- tables that are read to find out who is calling (passwords, invitations, register_tokens, enrolment_codes). They
-- hold hashes and ids, and only the access package reads them. RowLevelSecurityTest keeps this list honest.

-- Lets a range share an index with plain columns: PRIMARY KEY (merchant_id, product_id, versions WITHOUT OVERLAPS).
CREATE EXTENSION IF NOT EXISTS btree_gist;

-- Set by the application for each transaction. Without it this fails, and so does the query.
CREATE FUNCTION current_merchant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.merchant_id')::uuid;

CREATE PROCEDURE belongs_to_merchant(tenant_table regclass)
    LANGUAGE plpgsql AS $$
BEGIN
    EXECUTE format('ALTER TABLE %s ENABLE ROW LEVEL SECURITY', tenant_table);
    -- FORCE: the owner of the table obeys the policy too.
    EXECUTE format('ALTER TABLE %s FORCE ROW LEVEL SECURITY', tenant_table);
    EXECUTE format('CREATE POLICY own_merchant_only ON %s USING (merchant_id = current_merchant())', tenant_table);
END
$$;

CREATE TABLE merchants (
    merchant_id            uuid PRIMARY KEY DEFAULT uuidv7(),
    name                   text NOT NULL
        CONSTRAINT merchants_name_has_a_sane_length CHECK (length(name) BETWEEN 1 AND 200),
    -- Goes up by one with every change of products, promotions or taxes.
    price_book_version     bigint NOT NULL DEFAULT 1
        CONSTRAINT merchants_price_book_version_is_positive CHECK (price_book_version > 0),
    -- A till with a version below this one gets the whole price book instead of its changes. It is raised after a restore
    -- from a backup, because tills may have versions that were lost with the database.
    price_book_complete_before bigint NOT NULL DEFAULT 1,
    -- Earned per whole dollar. When spent, a point is worth a cent.
    points_per_dollar      integer NOT NULL DEFAULT 1
        CONSTRAINT merchants_points_per_dollar_in_range CHECK (points_per_dollar BETWEEN 0 AND 100),
    -- A drawer may be off by this much before somebody has to look at it.
    drawer_tolerance_cents bigint NOT NULL DEFAULT 100
        CONSTRAINT merchants_drawer_tolerance_not_negative CHECK (drawer_tolerance_cents >= 0),
    created_at             timestamptz NOT NULL DEFAULT now()
);
CALL belongs_to_merchant('merchants');
GRANT SELECT, UPDATE ON merchants TO pos_app;

CREATE TABLE stores (
    merchant_id   uuid NOT NULL REFERENCES merchants,
    store_id      uuid NOT NULL DEFAULT uuidv7(),
    name          text NOT NULL,
    address       text NOT NULL,
    -- An IANA name. It decides to which business day a sale belongs.
    time_zone     text NOT NULL,
    cash_rounding text NOT NULL
        CONSTRAINT stores_cash_rounding_is_known CHECK (cash_rounding IN ('NONE', 'NEAREST_NICKEL')),
    created_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, store_id),
    CONSTRAINT stores_name_once_per_merchant UNIQUE (merchant_id, name)
);
CALL belongs_to_merchant('stores');
GRANT SELECT, INSERT, UPDATE ON stores TO pos_app;

CREATE TABLE users (
    merchant_id uuid NOT NULL REFERENCES merchants,
    user_id     uuid NOT NULL DEFAULT uuidv7(),
    email       text NOT NULL
        CONSTRAINT users_email_is_lower_case CHECK (email = lower(email)),
    name        text NOT NULL,
    role        text NOT NULL
        CONSTRAINT users_role_is_known CHECK (role IN ('OWNER', 'MANAGER')),
    created_at  timestamptz NOT NULL DEFAULT now(),
    -- Set instead of deleting the row, because the audit log and closed discrepancies name this person.
    removed_at  timestamptz,
    PRIMARY KEY (merchant_id, user_id)
);
-- Across merchants, since the address alone says who is signing in.
CREATE UNIQUE INDEX users_email_once ON users (email) WHERE removed_at IS NULL;
CALL belongs_to_merchant('users');
GRANT SELECT, INSERT, UPDATE ON users TO pos_app;

CREATE TABLE passwords (
    email         text PRIMARY KEY,
    merchant_id   uuid NOT NULL,
    user_id       uuid NOT NULL,
    password_hash text NOT NULL,
    CONSTRAINT passwords_one_per_user UNIQUE (merchant_id, user_id),
    FOREIGN KEY (merchant_id, user_id) REFERENCES users
);
GRANT SELECT, INSERT, UPDATE, DELETE ON passwords TO pos_app;

CREATE TABLE invitations (
    token_hash  bytea PRIMARY KEY
        CONSTRAINT invitations_token_is_hashed CHECK (octet_length(token_hash) = 32),
    merchant_id uuid NOT NULL,
    user_id     uuid NOT NULL,
    expires_at  timestamptz NOT NULL,
    -- A new invitation replaces the one before it.
    CONSTRAINT invitations_one_per_user UNIQUE (merchant_id, user_id),
    FOREIGN KEY (merchant_id, user_id) REFERENCES users
);
GRANT SELECT, INSERT, UPDATE, DELETE ON invitations TO pos_app;

CREATE TABLE sign_in_failures (
    -- A hash of what is counted: a network, or an address tried from a network.
    counted_hash bytea NOT NULL,
    window_start timestamptz NOT NULL,
    failures     integer NOT NULL,
    PRIMARY KEY (counted_hash, window_start)
);
CREATE INDEX sign_in_failures_by_age ON sign_in_failures (window_start);
GRANT SELECT, INSERT, UPDATE, DELETE ON sign_in_failures TO pos_app;

CREATE TABLE registers (
    merchant_id  uuid NOT NULL,
    register_id  uuid NOT NULL DEFAULT uuidv7(),
    store_id     uuid NOT NULL,
    name         text NOT NULL,
    -- The last journal entry stored. The row is locked while a batch is stored, so entries stay in order.
    last_seq     bigint NOT NULL DEFAULT 0
        CONSTRAINT registers_last_seq_not_negative CHECK (last_seq >= 0),
    last_seen_at timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, register_id),
    CONSTRAINT registers_name_once_per_store UNIQUE (merchant_id, store_id, name),
    FOREIGN KEY (merchant_id, store_id) REFERENCES stores
);
CALL belongs_to_merchant('registers');
GRANT SELECT, INSERT, UPDATE ON registers TO pos_app;

CREATE TABLE register_tokens (
    token_hash  bytea PRIMARY KEY
        CONSTRAINT register_tokens_token_is_hashed CHECK (octet_length(token_hash) = 32),
    merchant_id uuid NOT NULL,
    register_id uuid NOT NULL,
    issued_at   timestamptz NOT NULL DEFAULT now(),
    -- Enrolling a replacement till locks the old one out.
    CONSTRAINT register_tokens_one_per_register UNIQUE (merchant_id, register_id),
    FOREIGN KEY (merchant_id, register_id) REFERENCES registers
);
GRANT SELECT, INSERT, UPDATE, DELETE ON register_tokens TO pos_app;

CREATE TABLE enrolment_codes (
    code_hash   bytea PRIMARY KEY
        CONSTRAINT enrolment_codes_code_is_hashed CHECK (octet_length(code_hash) = 32),
    merchant_id uuid NOT NULL,
    register_id uuid NOT NULL,
    expires_at  timestamptz NOT NULL,
    CONSTRAINT enrolment_codes_one_per_register UNIQUE (merchant_id, register_id),
    FOREIGN KEY (merchant_id, register_id) REFERENCES registers
);
GRANT SELECT, INSERT, UPDATE, DELETE ON enrolment_codes TO pos_app;

-- What people changed, and when. The application can add to it and read it, and nothing else.
CREATE TABLE audit_log (
    merchant_id uuid NOT NULL REFERENCES merchants,
    entry_id    uuid NOT NULL DEFAULT uuidv7(),
    happened_at timestamptz NOT NULL DEFAULT now(),
    -- NULL when a till did it.
    user_id     uuid,
    action      text NOT NULL,
    subject     text NOT NULL,
    PRIMARY KEY (merchant_id, entry_id),
    FOREIGN KEY (merchant_id, user_id) REFERENCES users
);
CALL belongs_to_merchant('audit_log');
GRANT SELECT, INSERT ON audit_log TO pos_app;
