-- DEC-ROUTING-RULES-001: administrator-defined routing rules evaluated by the backend when a new Case is created.
-- A rule matches when ANY of its conditions match (channel, customer, phrase in the first customer message);
-- a rule without conditions matches every new Case. The first matching rule (lowest position) that has an
-- available target sets the Case owner; it never sets any other status than the existing ASSIGN semantics.
CREATE TABLE assignment_rules (
    id                 UUID         NOT NULL DEFAULT uuidv7(),
    position           INTEGER      NOT NULL,
    name               VARCHAR(120) NOT NULL,
    enabled            BOOLEAN      NOT NULL DEFAULT TRUE,
    channel_ids        UUID[]       NOT NULL DEFAULT '{}',
    customer_ids       UUID[]       NOT NULL DEFAULT '{}',
    phrases            TEXT[]       NOT NULL DEFAULT '{}',
    target_type        VARCHAR(16)  NOT NULL,
    target_user_ids    UUID[]       NOT NULL,
    last_assigned_user_id UUID      NULL,
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version            BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT pk_assignment_rules PRIMARY KEY (id),
    CONSTRAINT ck_assignment_rules_name CHECK (char_length(btrim(name)) BETWEEN 1 AND 120),
    CONSTRAINT ck_assignment_rules_target_type CHECK (target_type IN ('USER', 'ROUND_ROBIN')),
    CONSTRAINT ck_assignment_rules_targets CHECK (
        cardinality(target_user_ids) >= 1
        AND (target_type = 'ROUND_ROBIN' OR cardinality(target_user_ids) = 1)
        AND cardinality(target_user_ids) <= 50),
    CONSTRAINT ck_assignment_rules_condition_size CHECK (
        cardinality(channel_ids) <= 200 AND cardinality(customer_ids) <= 200 AND cardinality(phrases) <= 50),
    CONSTRAINT ck_assignment_rules_position CHECK (position >= 0)
);

CREATE INDEX idx_assignment_rules_position ON assignment_rules (position, id) WHERE enabled;

-- Personal "out of office until" used by round-robin routing: an away user is skipped until the time passes.
ALTER TABLE users ADD COLUMN away_until TIMESTAMPTZ NULL;
