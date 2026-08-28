-- =====================================================================
-- Reporting Phase 0.0a — bring the loyalty module under Flyway.
--
-- WHY THIS EXISTS
-- `loyalty_program_config`, `loyalty_account`, `loyalty_ledger`, `loyalty_reward`
-- and `loyalty_redemption` are referenced by `util/TenantSqlIdentifiers`,
-- `loyalty/repository/LoyaltyRepository` and `PosSalePostingService`, but no
-- migration has ever created them — they exist only as Java string DDL inside
-- `DbCompany`. That makes tenant schemas non-reproducible: a schema provisioned
-- by an older build may be missing tables, columns, constraints or the seed rows.
--
-- Reporting cannot tolerate that (see docs/reporting/REPORTING_MASTER_PLAN.md
-- §1.1 and §5 Phase 0), so this migration makes Flyway authoritative. DDL is a
-- faithful, idempotent transcription of DbCompany.SQLLoyalty*; the Java methods
-- become dead code once V193 is applied everywhere and should call the function
-- below instead (see the follow-up note at the bottom).
--
-- Pattern follows V133 / V148 / V188: an idempotent
-- `public.ensure_<feature>_for_tenant(target_schema, company_id)` plpgsql
-- function, applied to every existing tenant by a DO loop, and reused by
-- `DbCompany` for new-tenant bootstrap.
-- =====================================================================

CREATE OR REPLACE FUNCTION public.ensure_loyalty_for_tenant(target_schema TEXT, target_company_id INTEGER)
RETURNS VOID AS $$
BEGIN
    IF target_schema IS NULL OR target_schema !~ '^c_[0-9]+$' THEN
        RAISE EXCEPTION 'Invalid tenant schema: %', target_schema;
    END IF;

    -- The loyalty tables FK into "Client"; skip tenants that have not been
    -- bootstrapped yet rather than failing the whole migration.
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.tables
        WHERE table_schema = target_schema AND table_name = 'Client'
    ) THEN
        RAISE NOTICE 'ensure_loyalty_for_tenant: skipping %, "Client" not present', target_schema;
        RETURN;
    END IF;

    -- ---------------------------------------------------------------
    -- loyalty_program_config
    -- ---------------------------------------------------------------
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.loyalty_program_config (
            program_id           BIGSERIAL PRIMARY KEY,
            branch_id            INTEGER,
            status               VARCHAR(20)    NOT NULL DEFAULT ''ACTIVE'',
            points_name          VARCHAR(40)    NOT NULL DEFAULT ''Points'',
            earn_amount          NUMERIC(14,2)  NOT NULL DEFAULT 10,
            earn_points          INTEGER        NOT NULL DEFAULT 1,
            min_eligible_amount  NUMERIC(14,2)  NOT NULL DEFAULT 1,
            expiry_months        INTEGER,
            created_at           TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at           TIMESTAMP      NOT NULL DEFAULT CURRENT_TIMESTAMP,
            CONSTRAINT loyalty_program_config_status_ck
                CHECK (status IN (''ACTIVE'',''PAUSED'',''DISABLED'')),
            CONSTRAINT loyalty_program_config_earn_amount_ck  CHECK (earn_amount > 0),
            CONSTRAINT loyalty_program_config_earn_points_ck  CHECK (earn_points > 0),
            CONSTRAINT loyalty_program_config_min_amount_ck   CHECK (min_eligible_amount >= 0),
            CONSTRAINT loyalty_program_config_expiry_ck
                CHECK (expiry_months IS NULL OR expiry_months > 0)
        )', target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_loyalty_program_branch_unique
           ON %I.loyalty_program_config (COALESCE(branch_id, 0))', target_schema);

    EXECUTE format('
        INSERT INTO %I.loyalty_program_config
            (branch_id, status, points_name, earn_amount, earn_points, min_eligible_amount)
        SELECT NULL, ''ACTIVE'', ''Points'', 10, 1, 1
        WHERE NOT EXISTS (
            SELECT 1 FROM %I.loyalty_program_config WHERE branch_id IS NULL
        )', target_schema, target_schema);

    -- ---------------------------------------------------------------
    -- loyalty_account
    -- ---------------------------------------------------------------
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.loyalty_account (
            loyalty_account_id  BIGSERIAL PRIMARY KEY,
            client_id           INTEGER      NOT NULL,
            branch_id           INTEGER,
            phone_normalized    VARCHAR(40),
            status              VARCHAR(20)  NOT NULL DEFAULT ''ACTIVE'',
            available_points    INTEGER      NOT NULL DEFAULT 0,
            pending_points      INTEGER      NOT NULL DEFAULT 0,
            lifetime_points     INTEGER      NOT NULL DEFAULT 0,
            redeemed_points     INTEGER      NOT NULL DEFAULT 0,
            expired_points      INTEGER      NOT NULL DEFAULT 0,
            tier_name           VARCHAR(40)  NOT NULL DEFAULT ''Base'',
            last_activity_at    TIMESTAMP,
            created_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at          TIMESTAMP    NOT NULL DEFAULT CURRENT_TIMESTAMP,
            CONSTRAINT loyalty_account_client_fk
                FOREIGN KEY (client_id) REFERENCES %I."Client" (c_id) ON DELETE CASCADE,
            CONSTRAINT loyalty_account_status_ck
                CHECK (status IN (''ACTIVE'',''PAUSED'',''BLOCKED'')),
            CONSTRAINT loyalty_account_points_ck
                CHECK (available_points >= 0 AND pending_points >= 0 AND lifetime_points >= 0
                       AND redeemed_points >= 0 AND expired_points >= 0)
        )', target_schema, target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_loyalty_account_client
           ON %I.loyalty_account (client_id)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_account_branch
           ON %I.loyalty_account (branch_id, last_activity_at DESC)', target_schema);

    -- ---------------------------------------------------------------
    -- loyalty_reward  (created before loyalty_redemption, which FKs to it)
    -- ---------------------------------------------------------------
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.loyalty_reward (
            reward_id        BIGSERIAL PRIMARY KEY,
            branch_id        INTEGER,
            reward_name      VARCHAR(120)  NOT NULL,
            reward_type      VARCHAR(40)   NOT NULL DEFAULT ''FIXED_DISCOUNT'',
            points_cost      INTEGER       NOT NULL,
            discount_amount  NUMERIC(14,2) NOT NULL DEFAULT 0,
            minimum_spend    NUMERIC(14,2) NOT NULL DEFAULT 0,
            status           VARCHAR(20)   NOT NULL DEFAULT ''ACTIVE'',
            created_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at       TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
            CONSTRAINT loyalty_reward_type_ck   CHECK (reward_type IN (''FIXED_DISCOUNT'')),
            CONSTRAINT loyalty_reward_status_ck CHECK (status IN (''ACTIVE'',''PAUSED'',''DISABLED'')),
            CONSTRAINT loyalty_reward_points_ck CHECK (points_cost > 0),
            CONSTRAINT loyalty_reward_amount_ck CHECK (discount_amount > 0 AND minimum_spend >= 0)
        )', target_schema);

    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_reward_branch_status
           ON %I.loyalty_reward (branch_id, status, points_cost)', target_schema);

    EXECUTE format('
        INSERT INTO %I.loyalty_reward
            (branch_id, reward_name, reward_type, points_cost, discount_amount, minimum_spend, status)
        SELECT NULL, ''100 Points = 10 LE'', ''FIXED_DISCOUNT'', 100, 10, 0, ''ACTIVE''
        WHERE NOT EXISTS (
            SELECT 1 FROM %I.loyalty_reward
            WHERE branch_id IS NULL AND reward_type = ''FIXED_DISCOUNT''
        )', target_schema, target_schema);

    -- ---------------------------------------------------------------
    -- loyalty_ledger
    -- ---------------------------------------------------------------
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.loyalty_ledger (
            ledger_id           BIGSERIAL PRIMARY KEY,
            loyalty_account_id  BIGINT        NOT NULL,
            client_id           INTEGER       NOT NULL,
            branch_id           INTEGER       NOT NULL,
            movement_type       VARCHAR(40)   NOT NULL,
            points_delta        INTEGER       NOT NULL,
            monetary_value      NUMERIC(14,2) NOT NULL DEFAULT 0,
            source_type         VARCHAR(40)   NOT NULL,
            source_id           VARCHAR(120)  NOT NULL,
            order_id            INTEGER,
            order_detail_id     INTEGER,
            idempotency_key     VARCHAR(200)  NOT NULL,
            note                VARCHAR(500),
            created_by          VARCHAR(120),
            expires_at          TIMESTAMP,
            created_at          TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
            CONSTRAINT loyalty_ledger_account_fk
                FOREIGN KEY (loyalty_account_id)
                REFERENCES %I.loyalty_account (loyalty_account_id) ON DELETE CASCADE,
            CONSTRAINT loyalty_ledger_client_fk
                FOREIGN KEY (client_id) REFERENCES %I."Client" (c_id) ON DELETE CASCADE,
            CONSTRAINT loyalty_ledger_type_ck CHECK (movement_type IN (
                ''EARN'',''REDEEM'',''RESERVE'',''RELEASE_RESERVATION'',''CONFIRM_REDEMPTION'',
                ''RETURN_REVERSAL'',''VOID_REVERSAL'',''EXPIRE'',''MANUAL_ADJUST'',''MIGRATION''))
        )', target_schema, target_schema, target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_loyalty_ledger_idempotency
           ON %I.loyalty_ledger (idempotency_key)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_ledger_account_time
           ON %I.loyalty_ledger (loyalty_account_id, created_at DESC)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_ledger_order
           ON %I.loyalty_ledger (branch_id, order_id)', target_schema);

    -- Reporting access path: loyalty liability and redemption rate by day/branch.
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_ledger_branch_created
           ON %I.loyalty_ledger (branch_id, created_at DESC, movement_type)', target_schema);

    -- ---------------------------------------------------------------
    -- loyalty_redemption
    -- ---------------------------------------------------------------
    EXECUTE format('
        CREATE TABLE IF NOT EXISTS %I.loyalty_redemption (
            redemption_id       BIGSERIAL PRIMARY KEY,
            loyalty_account_id  BIGINT        NOT NULL,
            client_id           INTEGER       NOT NULL,
            branch_id           INTEGER       NOT NULL,
            reward_id           BIGINT        NOT NULL,
            status              VARCHAR(30)   NOT NULL DEFAULT ''RESERVED'',
            reserved_points     INTEGER       NOT NULL,
            discount_amount     NUMERIC(14,2) NOT NULL,
            order_id            INTEGER,
            idempotency_key     VARCHAR(200)  NOT NULL,
            created_by          VARCHAR(120),
            reserved_at         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
            expires_at          TIMESTAMP     NOT NULL DEFAULT (CURRENT_TIMESTAMP + INTERVAL ''15 minutes''),
            confirmed_at        TIMESTAMP,
            released_at         TIMESTAMP,
            CONSTRAINT loyalty_redemption_account_fk
                FOREIGN KEY (loyalty_account_id)
                REFERENCES %I.loyalty_account (loyalty_account_id) ON DELETE CASCADE,
            CONSTRAINT loyalty_redemption_client_fk
                FOREIGN KEY (client_id) REFERENCES %I."Client" (c_id) ON DELETE CASCADE,
            CONSTRAINT loyalty_redemption_reward_fk
                FOREIGN KEY (reward_id) REFERENCES %I.loyalty_reward (reward_id),
            CONSTRAINT loyalty_redemption_status_ck
                CHECK (status IN (''RESERVED'',''CONFIRMED'',''RELEASED'',''EXPIRED'',''FAILED'')),
            CONSTRAINT loyalty_redemption_values_ck
                CHECK (reserved_points > 0 AND discount_amount > 0)
        )', target_schema, target_schema, target_schema, target_schema);

    EXECUTE format(
        'CREATE UNIQUE INDEX IF NOT EXISTS idx_loyalty_redemption_idempotency
           ON %I.loyalty_redemption (idempotency_key)', target_schema);
    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS idx_loyalty_redemption_account_status
           ON %I.loyalty_redemption (loyalty_account_id, status, reserved_at DESC)', target_schema);
END;
$$ LANGUAGE plpgsql;

COMMENT ON FUNCTION public.ensure_loyalty_for_tenant(TEXT, INTEGER) IS
    'Idempotently creates the loyalty_* tables, indexes and default seed rows in a tenant schema. Authoritative replacement for DbCompany.SQLLoyalty*.';

-- ---------------------------------------------------------------------
-- Apply to every existing tenant.
-- ---------------------------------------------------------------------
DO $$
DECLARE
    company_record RECORD;
    tenant_schema  TEXT;
BEGIN
    FOR company_record IN SELECT id FROM public."Company" ORDER BY id LOOP
        tenant_schema := format('c_%s', company_record.id);

        -- NOTE: information_schema.schemata has a column literally named
        -- schema_name, so the loop variable is deliberately called
        -- tenant_schema to avoid plpgsql shadowing the column reference.
        IF NOT EXISTS (
            SELECT 1 FROM information_schema.schemata s
            WHERE s.schema_name = tenant_schema
        ) THEN
            CONTINUE;
        END IF;

        PERFORM public.ensure_loyalty_for_tenant(tenant_schema, company_record.id);
    END LOOP;
END;
$$;

-- ---------------------------------------------------------------------
-- FOLLOW-UP (tracked as Phase 0.0c in docs/reporting/REPORTING_MASTER_PLAN.md):
-- delete DbCompany.SQLLoyaltyProgramConfig / SQLLoyaltyAccount / SQLLoyaltyLedger
-- / SQLLoyaltyReward / SQLLoyaltyRedemption and replace their call sites with
--     SELECT public.ensure_loyalty_for_tenant('<schema>', <companyId>)
-- exactly as DbCompany already does for ensure_supplier_receivables_for_tenant.
-- Leaving both in place is safe (all DDL here is IF NOT EXISTS) but keeps the
-- drift risk alive, so it should not be left indefinitely.
-- ---------------------------------------------------------------------
