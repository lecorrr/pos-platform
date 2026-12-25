-- Loyalty members and their points.
--
-- The balance of a member is the sum of the point_movements and is stored nowhere. A stored balance would be one row
-- that all tills update while they hand over their journals, and two tills with the same two customers would block
-- each other.

CREATE TABLE members (
    merchant_id uuid NOT NULL REFERENCES merchants,
    member_id   uuid NOT NULL DEFAULT uuidv7(),
    -- NULL once the customer asked to be forgotten.
    phone       text
        CONSTRAINT members_phone_is_a_us_number CHECK (phone ~ '^\+1[2-9][0-9]{9}$'),
    name        text NOT NULL,
    joined_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, member_id),
    CONSTRAINT members_phone_once_per_merchant UNIQUE (merchant_id, phone)
);
CALL belongs_to_merchant('members');
GRANT SELECT, INSERT, UPDATE ON members TO pos_app;

-- Points set aside for one sale, online and before it happens, so that no two tills spend the same points.
CREATE TABLE redemptions (
    merchant_id   uuid NOT NULL,
    redemption_id uuid NOT NULL,
    member_id     uuid NOT NULL,
    register_id   uuid NOT NULL,
    points        bigint NOT NULL
        CONSTRAINT redemptions_points_are_positive CHECK (points > 0),
    state         text NOT NULL
        CONSTRAINT redemptions_state_is_known CHECK (state IN ('HELD', 'SPENT', 'CANCELLED')),
    held_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, redemption_id),
    FOREIGN KEY (merchant_id, member_id) REFERENCES members,
    FOREIGN KEY (merchant_id, register_id) REFERENCES registers
);
CREATE INDEX redemptions_by_member ON redemptions (merchant_id, member_id);
CALL belongs_to_merchant('redemptions');
GRANT SELECT, INSERT, UPDATE ON redemptions TO pos_app;

CREATE TABLE point_movements (
    merchant_id uuid NOT NULL,
    member_id   uuid NOT NULL,
    -- What moved the points: a sale, a refund or a redemption. Each does it once.
    kind        text NOT NULL
        CONSTRAINT point_movements_kind_is_known CHECK (kind IN ('EARNED', 'TAKEN_BACK', 'REDEEMED', 'RELEASED')),
    cause_id    uuid NOT NULL,
    points      bigint NOT NULL,
    moved_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (merchant_id, kind, cause_id),
    FOREIGN KEY (merchant_id, member_id) REFERENCES members,
    CONSTRAINT point_movements_have_the_sign_of_their_kind
        CHECK (CASE WHEN kind IN ('EARNED', 'RELEASED') THEN points > 0 ELSE points < 0 END)
);
CREATE INDEX point_movements_by_member ON point_movements (merchant_id, member_id) INCLUDE (points);
CALL belongs_to_merchant('point_movements');
GRANT SELECT, INSERT ON point_movements TO pos_app;
