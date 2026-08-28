-- New tenant schemas are created after the historical Flyway tenant loops have
-- already run. Keep every post-legacy module reachable from one Flyway-owned,
-- idempotent completion function and fail company creation if the contract is
-- incomplete. This migration intentionally does not loop over existing c_*
-- schemas; it is applied when a new company is provisioned.

CREATE TABLE IF NOT EXISTS public.company_tenant_schema_version (
    company_id          INTEGER PRIMARY KEY
        REFERENCES public."Company" (id) ON DELETE CASCADE,
    schema_name         TEXT NOT NULL UNIQUE,
    foundation_version  INTEGER NOT NULL,
    provisioned_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finalized_at        TIMESTAMPTZ,
    CONSTRAINT company_tenant_schema_name_ck
        CHECK (schema_name ~ '^c_[0-9]+$')
);

CREATE OR REPLACE FUNCTION public.ensure_hr_payroll_foundation_for_tenant(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS VOID
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
    company_currency TEXT;
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_schema IS NULL OR target_schema <> expected_schema THEN
        RAISE EXCEPTION 'target_schema must equal %', expected_schema;
    END IF;
    IF to_regnamespace(target_schema) IS NULL THEN
        RAISE EXCEPTION 'Tenant schema % does not exist', target_schema;
    END IF;

    SELECT COALESCE(NULLIF(upper(trim(currency)), ''), 'EGP')
      INTO company_currency
      FROM public."Company"
     WHERE id = target_company_id;
    IF company_currency IS NULL THEN
        RAISE EXCEPTION 'Company % does not exist', target_company_id;
    END IF;

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_employee (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            employee_code VARCHAR(50) NOT NULL,
            pin_hash VARCHAR(100) NOT NULL,
            first_name VARCHAR(100) NOT NULL,
            last_name VARCHAR(100),
            user_id INT,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_by VARCHAR(100),
            UNIQUE (company_id, branch_id, employee_code),
            CONSTRAINT fk_hr_employee_public_user
                FOREIGN KEY (user_id) REFERENCES public.users(id),
            CONSTRAINT ck_hr_employee_active_user
                CHECK (NOT is_active OR user_id IS NOT NULL)
        )
    $ddl$, target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS ux_hr_employee_company_user ON %I.hr_employee (company_id, user_id) WHERE user_id IS NOT NULL', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_employee_branch_active ON %I.hr_employee (branch_id, is_active, user_id)', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_shift (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            shift_name VARCHAR(100) NOT NULL,
            start_time TIME NOT NULL,
            end_time TIME NOT NULL,
            grace_minutes INT NOT NULL DEFAULT 0,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_by VARCHAR(100),
            UNIQUE (company_id, branch_id, shift_name)
        )
    $ddl$, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_employee_shift (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE CASCADE,
            user_id INT,
            shift_id INT NOT NULL REFERENCES %I.hr_shift(id) ON DELETE CASCADE,
            effective_from DATE NOT NULL,
            effective_to DATE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_by VARCHAR(100)
        )
    $ddl$, target_schema, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_employee_shift_user_date ON %I.hr_employee_shift (user_id, effective_from DESC, effective_to)', target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS ux_hr_employee_shift_open_user ON %I.hr_employee_shift (company_id, branch_id, user_id) WHERE user_id IS NOT NULL AND effective_to IS NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_attendance_log (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE CASCADE,
            user_id INT,
            action_type VARCHAR(50) NOT NULL,
            action_time TIMESTAMP NOT NULL,
            source VARCHAR(100),
            device_id VARCHAR(100),
            ip_address VARCHAR(45),
            user_agent TEXT,
            remarks TEXT,
            correction_reason TEXT,
            manager_id VARCHAR(100),
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100)
        )
    $ddl$, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_log_employee ON %I.hr_attendance_log (employee_id, action_time DESC)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_log_user_time ON %I.hr_attendance_log (user_id, action_time DESC)', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_attendance_day (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE CASCADE,
            user_id INT,
            attendance_date DATE NOT NULL,
            clock_in TIMESTAMP,
            clock_out TIMESTAMP,
            working_minutes INT NOT NULL DEFAULT 0,
            break_minutes INT NOT NULL DEFAULT 0,
            late_minutes INT NOT NULL DEFAULT 0,
            overtime_minutes INT NOT NULL DEFAULT 0,
            session_count INT NOT NULL DEFAULT 0,
            status VARCHAR(50) NOT NULL,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (company_id, branch_id, employee_id, attendance_date),
            CONSTRAINT ck_hr_attendance_day_session_count CHECK (session_count >= 0)
        )
    $ddl$, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_date ON %I.hr_attendance_day (attendance_date, branch_id)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_user_date ON %I.hr_attendance_day (user_id, attendance_date DESC)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_open_session ON %I.hr_attendance_day (clock_in) WHERE clock_out IS NULL AND clock_in IS NOT NULL', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_attendance_day_open_user ON %I.hr_attendance_day (branch_id, user_id, attendance_date DESC) WHERE clock_out IS NULL AND clock_in IS NOT NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.hr_leave_request (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT NOT NULL,
            user_id INT NOT NULL REFERENCES public.users(id),
            leave_type VARCHAR(30) NOT NULL DEFAULT 'ANNUAL',
            start_date DATE NOT NULL,
            end_date DATE NOT NULL,
            status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
            notes TEXT,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_by VARCHAR(100),
            CONSTRAINT ck_hr_leave_dates CHECK (end_date >= start_date),
            CONSTRAINT ck_hr_leave_type CHECK (leave_type IN ('ANNUAL')),
            CONSTRAINT ck_hr_leave_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'))
        )
    $ddl$, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_hr_leave_calendar ON %I.hr_leave_request (company_id, branch_id, status, start_date, end_date, user_id)', target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS ux_hr_leave_approved_period ON %I.hr_leave_request (company_id, branch_id, user_id, leave_type, start_date, end_date) WHERE status = ''APPROVED''', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_settings (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL UNIQUE,
            default_currency VARCHAR(3) NOT NULL DEFAULT 'EGP',
            default_frequency VARCHAR(30) NOT NULL DEFAULT 'MONTHLY'
                CHECK (default_frequency IN ('WEEKLY','BIWEEKLY','MONTHLY','CUSTOM')),
            auto_include_attendance BOOLEAN NOT NULL DEFAULT TRUE,
            overtime_rate_multiplier DECIMAL(5,2) NOT NULL DEFAULT 1.50,
            late_deduction_per_minute DECIMAL(19,4) NOT NULL DEFAULT 0,
            salary_expense_account_id UUID,
            salary_payable_account_id UUID,
            cash_bank_account_id UUID,
            deduction_payable_account_id UUID,
            timezone_id VARCHAR(80) NOT NULL DEFAULT 'Africa/Cairo',
            week_start_day VARCHAR(12) NOT NULL DEFAULT 'SUNDAY',
            work_week_days VARCHAR(100) NOT NULL DEFAULT 'SUNDAY,MONDAY,TUESDAY,WEDNESDAY,THURSDAY',
            monthly_cutoff_day SMALLINT NOT NULL DEFAULT 25,
            version INT NOT NULL DEFAULT 0,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100),
            CONSTRAINT ck_payroll_settings_monthly_cutoff CHECK (monthly_cutoff_day BETWEEN 1 AND 28)
        )
    $ddl$, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_allowance_type (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            code VARCHAR(50) NOT NULL,
            name VARCHAR(150) NOT NULL,
            is_taxable BOOLEAN NOT NULL DEFAULT FALSE,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100),
            UNIQUE (company_id, code)
        )
    $ddl$, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_deduction_type (
            id SERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            code VARCHAR(50) NOT NULL,
            name VARCHAR(150) NOT NULL,
            is_statutory BOOLEAN NOT NULL DEFAULT FALSE,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100),
            UNIQUE (company_id, code)
        )
    $ddl$, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_salary_profile (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE RESTRICT,
            user_id INT REFERENCES public.users(id),
            branch_id INT NOT NULL,
            job_title VARCHAR(150),
            salary_type VARCHAR(30) NOT NULL DEFAULT 'MONTHLY'
                CHECK (salary_type IN ('MONTHLY','WEEKLY','DAILY','HOURLY','FLEXIBLE','COMMISSION')),
            base_salary DECIMAL(19,4) NOT NULL DEFAULT 0,
            currency_code VARCHAR(3) NOT NULL DEFAULT 'EGP',
            payroll_frequency VARCHAR(30) NOT NULL DEFAULT 'MONTHLY'
                CHECK (payroll_frequency IN ('WEEKLY','BIWEEKLY','MONTHLY','CUSTOM')),
            salary_expense_account_id UUID,
            salary_payable_account_id UUID,
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            effective_from DATE NOT NULL,
            effective_to DATE,
            version INT NOT NULL DEFAULT 0,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100),
            UNIQUE (company_id, employee_id, effective_from),
            CONSTRAINT ck_payroll_active_profile_user CHECK (NOT is_active OR user_id IS NOT NULL)
        )
    $ddl$, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_psp_company_employee_active ON %I.payroll_salary_profile (company_id, employee_id, is_active)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_psp_company_branch_active ON %I.payroll_salary_profile (company_id, branch_id, is_active)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_profile_user_effective ON %I.payroll_salary_profile (company_id, user_id, effective_from DESC, effective_to) WHERE user_id IS NOT NULL', target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS ux_payroll_profile_user_effective ON %I.payroll_salary_profile (company_id, user_id, effective_from) WHERE user_id IS NOT NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_salary_component (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            salary_profile_id BIGINT NOT NULL REFERENCES %I.payroll_salary_profile(id) ON DELETE CASCADE,
            component_type VARCHAR(20) NOT NULL CHECK (component_type IN ('ALLOWANCE','DEDUCTION')),
            allowance_type_id INT REFERENCES %I.payroll_allowance_type(id) ON DELETE SET NULL,
            deduction_type_id INT REFERENCES %I.payroll_deduction_type(id) ON DELETE SET NULL,
            calc_method VARCHAR(20) NOT NULL DEFAULT 'FIXED' CHECK (calc_method IN ('FIXED','PERCENTAGE')),
            amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            percentage DECIMAL(7,4),
            is_active BOOLEAN NOT NULL DEFAULT TRUE,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100)
        )
    $ddl$, target_schema, target_schema, target_schema, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_adjustment (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE RESTRICT,
            user_id INT REFERENCES public.users(id),
            payroll_run_id BIGINT,
            adjustment_type VARCHAR(20) NOT NULL CHECK (adjustment_type IN ('ALLOWANCE','DEDUCTION')),
            adjustment_code VARCHAR(50) NOT NULL,
            description TEXT,
            amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            effective_date DATE NOT NULL,
            status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
                CHECK (status IN ('PENDING','APPROVED','REJECTED','APPLIED','CANCELLED')),
            approved_by VARCHAR(100),
            approved_at TIMESTAMP,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100)
        )
    $ddl$, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pa_company_employee_status ON %I.payroll_adjustment (company_id, employee_id, status, effective_date)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_adjustment_user_status ON %I.payroll_adjustment (company_id, user_id, status, effective_date) WHERE user_id IS NOT NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_run (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT,
            run_label VARCHAR(200),
            period_start DATE NOT NULL,
            period_end DATE NOT NULL,
            frequency VARCHAR(30) NOT NULL,
            currency_code VARCHAR(3) NOT NULL DEFAULT 'EGP',
            status VARCHAR(30) NOT NULL DEFAULT 'DRAFT'
                CHECK (status IN ('DRAFT','CALCULATED','APPROVED','POSTING_IN_PROGRESS','POSTED','PARTIALLY_PAID','PAID','CANCELLED','FAILED_POSTING','REVERSED')),
            total_gross DECIMAL(19,4) NOT NULL DEFAULT 0,
            total_deductions DECIMAL(19,4) NOT NULL DEFAULT 0,
            total_net DECIMAL(19,4) NOT NULL DEFAULT 0,
            employee_count INT NOT NULL DEFAULT 0,
            approved_by VARCHAR(100),
            approved_at TIMESTAMP,
            posting_request_id UUID,
            posted_journal_id UUID,
            posted_at TIMESTAMP,
            version INT NOT NULL DEFAULT 0,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100)
        )
    $ddl$, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pr_company_branch_period ON %I.payroll_run (company_id, branch_id, period_start, period_end, status)', target_schema);
    EXECUTE format('CREATE UNIQUE INDEX IF NOT EXISTS ux_payroll_run_scope_period ON %I.payroll_run (company_id, COALESCE(branch_id, 0), frequency, currency_code, period_start, period_end) WHERE status NOT IN (''CANCELLED'', ''REVERSED'')', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_run_line (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            payroll_run_id BIGINT NOT NULL REFERENCES %I.payroll_run(id) ON DELETE CASCADE,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE RESTRICT,
            user_id INT REFERENCES public.users(id),
            salary_profile_id BIGINT NOT NULL REFERENCES %I.payroll_salary_profile(id) ON DELETE RESTRICT,
            base_salary DECIMAL(19,4) NOT NULL DEFAULT 0,
            total_allowances DECIMAL(19,4) NOT NULL DEFAULT 0,
            total_deductions DECIMAL(19,4) NOT NULL DEFAULT 0,
            wage_reduction_total DECIMAL(19,4) NOT NULL DEFAULT 0,
            withholding_total DECIMAL(19,4) NOT NULL DEFAULT 0,
            gross_salary DECIMAL(19,4) NOT NULL DEFAULT 0,
            net_salary DECIMAL(19,4) NOT NULL DEFAULT 0,
            paid_amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            remaining_amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            payment_status VARCHAR(20) NOT NULL DEFAULT 'UNPAID'
                CHECK (payment_status IN ('UNPAID','PARTIALLY_PAID','PAID')),
            working_days INT NOT NULL DEFAULT 0,
            absent_days INT NOT NULL DEFAULT 0,
            late_minutes INT NOT NULL DEFAULT 0,
            overtime_minutes INT NOT NULL DEFAULT 0,
            salary_type VARCHAR(30),
            payroll_frequency VARCHAR(30),
            currency_code VARCHAR(3),
            calculation_snapshot_json TEXT,
            notes TEXT,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        )
    $ddl$, target_schema, target_schema, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_prl_company_run ON %I.payroll_run_line (company_id, payroll_run_id)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_prl_company_employee ON %I.payroll_run_line (company_id, employee_id)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_run_line_user ON %I.payroll_run_line (company_id, user_id, payroll_run_id) WHERE user_id IS NOT NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_run_line_component (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            payroll_run_line_id BIGINT NOT NULL REFERENCES %I.payroll_run_line(id) ON DELETE CASCADE,
            component_type VARCHAR(20) NOT NULL CHECK (component_type IN ('ALLOWANCE','DEDUCTION')),
            type_id INT,
            type_code VARCHAR(50),
            type_name VARCHAR(150),
            calc_method VARCHAR(20),
            amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            source VARCHAR(30) NOT NULL DEFAULT 'PROFILE'
                CHECK (source IN ('PROFILE','ADJUSTMENT','ATTENDANCE'))
        )
    $ddl$, target_schema, target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_payment (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            payroll_run_id BIGINT NOT NULL REFERENCES %I.payroll_run(id) ON DELETE RESTRICT,
            payment_date DATE NOT NULL,
            payment_method VARCHAR(50),
            total_amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            currency_code VARCHAR(3) NOT NULL DEFAULT 'EGP',
            reference_number VARCHAR(100),
            status VARCHAR(20) NOT NULL DEFAULT 'COMPLETED' CHECK (status IN ('COMPLETED','CANCELLED')),
            posting_request_id UUID,
            journal_id UUID,
            posted_at TIMESTAMP,
            notes TEXT,
            version INT NOT NULL DEFAULT 0,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            created_by VARCHAR(100),
            updated_by VARCHAR(100)
        )
    $ddl$, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pp_company_run ON %I.payroll_payment (company_id, payroll_run_id)', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_payment_line (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            payroll_payment_id BIGINT NOT NULL REFERENCES %I.payroll_payment(id) ON DELETE CASCADE,
            payroll_run_line_id BIGINT NOT NULL REFERENCES %I.payroll_run_line(id) ON DELETE RESTRICT,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE RESTRICT,
            user_id INT REFERENCES public.users(id),
            net_salary DECIMAL(19,4) NOT NULL DEFAULT 0,
            paid_amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            remaining_amount DECIMAL(19,4) NOT NULL DEFAULT 0,
            payment_method VARCHAR(50),
            payment_status VARCHAR(20) NOT NULL DEFAULT 'UNPAID'
                CHECK (payment_status IN ('UNPAID','PARTIALLY_PAID','PAID')),
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
        )
    $ddl$, target_schema, target_schema, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_ppl_company_employee ON %I.payroll_payment_line (company_id, employee_id)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_payment_line_user ON %I.payroll_payment_line (company_id, user_id, payroll_payment_id) WHERE user_id IS NOT NULL', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_audit_log (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            branch_id INT,
            entity_type VARCHAR(50) NOT NULL,
            entity_id VARCHAR(100) NOT NULL,
            action VARCHAR(100) NOT NULL,
            old_value_json TEXT,
            new_value_json TEXT,
            performed_by VARCHAR(100),
            performed_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            remarks TEXT
        )
    $ddl$, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_pal_company_entity ON %I.payroll_audit_log (company_id, entity_type, entity_id)', target_schema);

    EXECUTE format($ddl$
        CREATE TABLE IF NOT EXISTS %I.payroll_run_attendance_day (
            id BIGSERIAL PRIMARY KEY,
            company_id INT NOT NULL,
            payroll_run_id BIGINT NOT NULL REFERENCES %I.payroll_run(id) ON DELETE CASCADE,
            payroll_run_line_id BIGINT NOT NULL REFERENCES %I.payroll_run_line(id) ON DELETE CASCADE,
            employee_id INT NOT NULL REFERENCES %I.hr_employee(id) ON DELETE RESTRICT,
            user_id INT NOT NULL REFERENCES public.users(id),
            branch_id INT NOT NULL,
            attendance_date DATE NOT NULL,
            shift_id INT,
            scheduled_minutes INT NOT NULL DEFAULT 0,
            worked_minutes INT NOT NULL DEFAULT 0,
            break_minutes INT NOT NULL DEFAULT 0,
            late_minutes INT NOT NULL DEFAULT 0,
            overtime_minutes INT NOT NULL DEFAULT 0,
            payable_minutes INT NOT NULL DEFAULT 0,
            day_status VARCHAR(30) NOT NULL,
            is_paid_leave BOOLEAN NOT NULL DEFAULT FALSE,
            source_attendance_day_id BIGINT,
            created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
            UNIQUE (company_id, payroll_run_id, user_id, attendance_date),
            CHECK (scheduled_minutes >= 0 AND worked_minutes >= 0 AND break_minutes >= 0),
            CHECK (late_minutes >= 0 AND overtime_minutes >= 0 AND payable_minutes >= 0)
        )
    $ddl$, target_schema, target_schema, target_schema, target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_attendance_run_line ON %I.payroll_run_attendance_day (company_id, payroll_run_line_id, attendance_date)', target_schema);
    EXECUTE format('CREATE INDEX IF NOT EXISTS idx_payroll_attendance_user_date ON %I.payroll_run_attendance_day (company_id, user_id, attendance_date)', target_schema);

    EXECUTE format(
        'INSERT INTO %I.payroll_settings (company_id, default_currency, created_by, updated_by) VALUES ($1, $2, ''company-bootstrap'', ''company-bootstrap'') ON CONFLICT (company_id) DO NOTHING',
        target_schema
    ) USING target_company_id, company_currency;
END;
$$;

-- V162 refreshed the product-import creator from the older V89 body and
-- accidentally dropped the V90 audit table plus the V91 file metadata for
-- tenants created after that migration.  Keep the current RECEIVE constraint,
-- while explicitly composing all three generations for new companies.
CREATE OR REPLACE FUNCTION public.ensure_inventory_import_current_for_tenant(
    target_schema TEXT
) RETURNS VOID
LANGUAGE plpgsql
AS $$
BEGIN
    IF target_schema IS NULL OR target_schema NOT LIKE 'c\_%' ESCAPE '\' THEN
        RAISE EXCEPTION 'Inventory import tenant schema must start with c_: %', target_schema;
    END IF;

    PERFORM public.create_inventory_product_import_tables_for_tenant_v90(target_schema);
    PERFORM public.create_inventory_product_import_tables_for_tenant(target_schema);

    EXECUTE format('
        ALTER TABLE %I.inventory_import_batch
            ADD COLUMN IF NOT EXISTS original_file_key VARCHAR(500),
            ADD COLUMN IF NOT EXISTS original_file_size BIGINT,
            ADD COLUMN IF NOT EXISTS original_content_type VARCHAR(120),
            ADD COLUMN IF NOT EXISTS original_uploaded_at TIMESTAMPTZ,
            ADD COLUMN IF NOT EXISTS error_report_file_key VARCHAR(500),
            ADD COLUMN IF NOT EXISTS error_report_file_size BIGINT,
            ADD COLUMN IF NOT EXISTS error_report_generated_at TIMESTAMPTZ
    ', target_schema);

    EXECUTE format(
        'CREATE INDEX IF NOT EXISTS %I ON %I.inventory_import_batch (company_id, branch_id, updated_at DESC)',
        'idx_' || target_schema || '_inventory_import_batch_scope_updated',
        target_schema
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.complete_new_company_tenant_provisioning(
    target_schema TEXT,
    target_company_id INTEGER
) RETURNS BOOLEAN
LANGUAGE plpgsql
AS $$
DECLARE
    expected_schema TEXT := format('c_%s', target_company_id);
    required_table TEXT;
    missing_tables TEXT[] := ARRAY[]::TEXT[];
BEGIN
    IF target_company_id IS NULL OR target_company_id <= 0 THEN
        RAISE EXCEPTION 'target_company_id must be positive';
    END IF;
    IF target_schema IS NULL OR target_schema <> expected_schema THEN
        RAISE EXCEPTION 'target_schema must equal %', expected_schema;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public."Company" WHERE id = target_company_id) THEN
        RAISE EXCEPTION 'Company % does not exist', target_company_id;
    END IF;

    PERFORM pg_advisory_xact_lock(hashtextextended('company-schema:' || target_company_id, 0));
    EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', target_schema);

    -- Historical loop-only modules.
    PERFORM public.ensure_hr_payroll_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.create_offline_sync_tables_for_tenant(target_schema);
    PERFORM public.ensure_offline_sync_posting_mvp_for_tenant(target_schema);
    PERFORM public.ensure_offline_sync_batch_finalization_for_tenant(target_schema);
    PERFORM public.ensure_offline_sync_finance_capture_for_tenant(target_schema);
    PERFORM public.create_inventory_pricing_engine_tables_for_tenant(target_schema);
    PERFORM public.create_inventory_fx_pricing_tables_for_tenant(target_schema);
    PERFORM public.add_inventory_usd_purchase_rate_for_tenant(target_schema);
    PERFORM public.ensure_inventory_import_current_for_tenant(target_schema);
    PERFORM public.create_pos_receipt_sequences_tables_for_tenant(target_schema, target_company_id);

    -- Idempotent Flyway-owned compatibility and current inventory modules.
    PERFORM public.create_serialized_inventory_tables_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_serialized_inventory_product_unit_table_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_serialized_inventory_unit_costing_for_tenant(target_schema);
    PERFORM public.ensure_serialized_inventory_imei_constraints_for_tenant(target_schema);
    PERFORM public.ensure_serialized_inventory_unit_template_overrides_for_tenant(target_schema);
    PERFORM public.notification_bootstrap_tenant(target_schema);
    PERFORM public.ensure_client_tradein_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_ar_open_items_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_ap_open_items_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_receipt_hardening_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_credit_debit_notes_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_supplier_receivables_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_openitems_opening_import_audit_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_workspace_receipt_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_damage_foundation_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_catalog_phase3_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_catalog_phase3_hardening_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_document_lifecycle_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_document_quantity_posting_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_inventory_product_draft_approval_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_loyalty_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_reporting_views_for_tenant(target_schema, target_company_id);
    PERFORM public.ensure_reporting_facts_for_tenant(target_schema, target_company_id);

    FOREACH required_table IN ARRAY ARRAY[
        'users', 'Client', 'ClientReceipts', 'PosShiftPeriod', 'shift_event', 'shift_cash_movement',
        'hr_employee', 'hr_shift', 'hr_employee_shift', 'hr_attendance_log', 'hr_attendance_day', 'hr_leave_request',
        'payroll_settings', 'payroll_allowance_type', 'payroll_deduction_type', 'payroll_salary_profile',
        'payroll_salary_component', 'payroll_adjustment', 'payroll_run', 'payroll_run_line',
        'payroll_run_line_component', 'payroll_payment', 'payroll_payment_line', 'payroll_audit_log',
        'payroll_run_attendance_day',
        'pos_device', 'pos_sync_batch', 'pos_offline_order_import', 'pos_idempotency_key',
        'pos_offline_order_error', 'pos_bootstrap_version', 'pos_device_session', 'pos_sync_audit_log',
        'inventory_product', 'inventory_branch_product', 'inventory_product_unit', 'inventory_stock_movement',
        'inventory_dynamic_pricing_policy', 'inventory_product_price_history', 'inventory_price_recommendation_run',
        'inventory_price_adjustment_batch', 'inventory_pricing_audit_log', 'inventory_fx_product_impact',
        'inventory_import_batch', 'inventory_import_row', 'inventory_import_error', 'inventory_import_audit_log',
        'inventory_document', 'inventory_document_line', 'inventory_product_draft', 'inventory_product_draft_activity',
        'notification_event', 'notification_fanout_job', 'notification_recipient', 'notification_feed_change',
        'loyalty_program_config', 'rpt_product', 'rpt_fact_sales_line_daily'
    ]
    LOOP
        IF to_regclass(format('%I.%I', target_schema, required_table)) IS NULL THEN
            missing_tables := array_append(missing_tables, required_table);
        END IF;
    END LOOP;

    IF cardinality(missing_tables) > 0 THEN
        RAISE EXCEPTION 'Tenant schema % is incomplete; missing tables/views: %', target_schema, array_to_string(missing_tables, ', ');
    END IF;

    INSERT INTO public.company_tenant_schema_version (
        company_id, schema_name, foundation_version, provisioned_at
    ) VALUES (
        target_company_id, target_schema, 215, NOW()
    )
    ON CONFLICT (company_id) DO UPDATE SET
        schema_name = EXCLUDED.schema_name,
        foundation_version = EXCLUDED.foundation_version,
        provisioned_at = NOW(),
        finalized_at = NULL;

    RETURN TRUE;
END;
$$;

CREATE OR REPLACE FUNCTION public.finalize_new_company_defaults(target_company_id INTEGER)
RETURNS BOOLEAN
LANGUAGE plpgsql
AS $$
DECLARE
    target_schema TEXT := format('c_%s', target_company_id);
    branch_record RECORD;
    missing_defaults TEXT[] := ARRAY[]::TEXT[];
    missing_branch_hr_shift BOOLEAN := FALSE;
    missing_payroll_settings BOOLEAN := FALSE;
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM public.company_tenant_schema_version
        WHERE company_id = target_company_id AND foundation_version >= 215
    ) THEN
        RAISE EXCEPTION 'Company % tenant schema has not completed Flyway provisioning', target_company_id;
    END IF;

    -- Branch creation runs before this finalizer. Seed the standard schedule
    -- and make the payroll account defaults point at the chart just created by
    -- FinanceDefaultAccountsService.
    FOR branch_record IN
        SELECT "branchId" AS branch_id
          FROM public."Branch"
         WHERE "companyId" = target_company_id
         ORDER BY "branchId"
    LOOP
        EXECUTE format($sql$
            INSERT INTO %I.hr_shift (
                company_id, branch_id, shift_name, start_time, end_time,
                grace_minutes, is_active, created_by, updated_by
            )
            SELECT $1, $2, 'Standard Shift', TIME '12:00:00', TIME '00:00:00',
                   15, TRUE, 'company-bootstrap', 'company-bootstrap'
            WHERE NOT EXISTS (SELECT 1 FROM %I.hr_shift WHERE branch_id = $2)
        $sql$, target_schema, target_schema)
        USING target_company_id, branch_record.branch_id;
    END LOOP;

    EXECUTE format($sql$
        UPDATE %I.payroll_settings settings
           SET default_currency = COALESCE(NULLIF(upper(trim(company.currency)), ''), 'EGP'),
               salary_expense_account_id = expense.account_id,
               salary_payable_account_id = payable.account_id,
               cash_bank_account_id = cash.account_id,
               deduction_payable_account_id = deductions.account_id,
               updated_at = CURRENT_TIMESTAMP,
               updated_by = 'company-bootstrap'
          FROM public."Company" company
          LEFT JOIN public.finance_account expense
            ON expense.company_id = company.id AND expense.account_code = '6200' AND expense.status = 'active'
          LEFT JOIN public.finance_account payable
            ON payable.company_id = company.id AND payable.account_code = '2500' AND payable.status = 'active'
          LEFT JOIN public.finance_account cash
            ON cash.company_id = company.id AND cash.account_code = '1011' AND cash.status = 'active'
          LEFT JOIN public.finance_account deductions
            ON deductions.company_id = company.id AND deductions.account_code = '2100' AND deductions.status = 'active'
         WHERE settings.company_id = $1 AND company.id = $1
    $sql$, target_schema) USING target_company_id;

    IF NOT EXISTS (SELECT 1 FROM public.tenants WHERE tenant_id = target_company_id) THEN
        missing_defaults := array_append(missing_defaults, 'tenants');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.onboarding_states WHERE tenant_id = target_company_id) THEN
        missing_defaults := array_append(missing_defaults, 'onboarding_states');
    END IF;
    IF NOT EXISTS (SELECT 1 FROM public.tenant_role_assignments WHERE tenant_id = target_company_id AND role_id = 'Owner') THEN
        missing_defaults := array_append(missing_defaults, 'owner_role_assignment');
    END IF;

    IF EXISTS (SELECT 1 FROM public."Branch" WHERE "companyId" = target_company_id) THEN
        IF NOT EXISTS (SELECT 1 FROM public.finance_account WHERE company_id = target_company_id AND account_code = '2500' AND status = 'active') THEN
            missing_defaults := array_append(missing_defaults, 'finance_account_2500');
        END IF;
        IF EXISTS (
            SELECT 1
              FROM public."Branch" branch
             WHERE branch."companyId" = target_company_id
               AND NOT EXISTS (
                   SELECT 1 FROM public.finance_account_mapping mapping
                    WHERE mapping.company_id = target_company_id
                      AND mapping.branch_id = branch."branchId"
                      AND mapping.mapping_key = 'pos.sales'
                      AND mapping.status = 'active'
               )
        ) THEN
            missing_defaults := array_append(missing_defaults, 'branch_finance_mappings');
        END IF;
        IF EXISTS (
            SELECT 1
              FROM public."Branch" branch
             WHERE branch."companyId" = target_company_id
               AND NOT EXISTS (
                   SELECT 1
                     FROM pg_catalog.pg_tables ignored
                    WHERE ignored.schemaname = target_schema
                      AND ignored.tablename = 'PosOrder_' || branch."branchId"
               )
        ) THEN
            missing_defaults := array_append(missing_defaults, 'branch_legacy_tables');
        END IF;
        EXECUTE format($sql$
            SELECT EXISTS (
                SELECT 1
                  FROM public."Branch" branch
                 WHERE branch."companyId" = $1
                   AND NOT EXISTS (
                       SELECT 1 FROM %I.hr_shift shift
                        WHERE shift.branch_id = branch."branchId" AND shift.is_active = TRUE
                   )
            )
        $sql$, target_schema)
        INTO missing_branch_hr_shift USING target_company_id;
        IF missing_branch_hr_shift THEN
            missing_defaults := array_append(missing_defaults, 'branch_hr_shift');
        END IF;
    END IF;

    EXECUTE format('SELECT NOT EXISTS (SELECT 1 FROM %I.payroll_settings WHERE company_id = $1)', target_schema)
       INTO missing_payroll_settings USING target_company_id;
    IF missing_payroll_settings THEN
        missing_defaults := array_append(missing_defaults, 'payroll_settings');
    END IF;

    IF cardinality(missing_defaults) > 0 THEN
        RAISE EXCEPTION 'Company % defaults are incomplete: %', target_company_id, array_to_string(missing_defaults, ', ');
    END IF;

    UPDATE public.company_tenant_schema_version
       SET finalized_at = NOW()
     WHERE company_id = target_company_id;
    RETURN TRUE;
END;
$$;

COMMENT ON FUNCTION public.complete_new_company_tenant_provisioning(TEXT, INTEGER) IS
    'Completes and verifies all Flyway-owned tenant modules for a newly created company schema. Does not scan or mutate existing tenant schemas.';

COMMENT ON FUNCTION public.finalize_new_company_defaults(INTEGER) IS
    'Verifies tenant/onboarding/owner/branch/finance/payroll defaults before the new-company transaction commits.';
