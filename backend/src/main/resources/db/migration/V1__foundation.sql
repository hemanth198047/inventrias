-- V1: foundation - legal entity, locations, users, roles/permissions, audit log, feature flags.
-- Reference data (roles, permissions, flags) lives here; demo data does NOT (see db/demo).

CREATE EXTENSION IF NOT EXISTS citext;
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE FUNCTION touch_updated_at() RETURNS trigger AS $$
BEGIN
    NEW.updated_at := now();
    NEW.version := OLD.version + 1;
    RETURN NEW;
END $$ LANGUAGE plpgsql;

CREATE TABLE org_entity (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name          text        NOT NULL CHECK (length(btrim(name)) > 0),
    legal_name    text,
    country_code  char(2)     NOT NULL DEFAULT 'IN',
    currency_code char(3)     NOT NULL DEFAULT 'INR',
    timezone      text        NOT NULL DEFAULT 'Asia/Kolkata',
    pan           text        CHECK (pan IS NULL OR pan ~ '^[A-Z]{5}[0-9]{4}[A-Z]$'),
    gstin         text        CHECK (gstin IS NULL OR gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    state_code    char(2)     CHECK (state_code IS NULL OR state_code ~ '^[0-9]{2}$'),
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       integer     NOT NULL DEFAULT 0
);
CREATE TRIGGER trg_org_entity_touch BEFORE UPDATE ON org_entity FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE location (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid        NOT NULL REFERENCES org_entity(id),
    code          citext      NOT NULL CHECK (code ~ '^[A-Za-z0-9_-]{1,20}$'),
    name          text        NOT NULL CHECK (length(btrim(name)) > 0),
    location_type text        NOT NULL CHECK (location_type IN ('HEAD_OFFICE','STORE','WAREHOUSE')),
    address_line1 text,
    address_line2 text,
    city          text,
    state_code    char(2)     CHECK (state_code IS NULL OR state_code ~ '^[0-9]{2}$'),
    postal_code   text,
    gstin         text        CHECK (gstin IS NULL OR gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    is_active     boolean     NOT NULL DEFAULT true,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    version       integer     NOT NULL DEFAULT 0,
    UNIQUE (entity_id, code),
    UNIQUE (id, entity_id)
);
CREATE TRIGGER trg_location_touch BEFORE UPDATE ON location FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE app_user (
    id                    uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    username              citext      NOT NULL UNIQUE CHECK (username ~ '^[A-Za-z0-9._-]{3,40}$'),
    display_name          text        NOT NULL CHECK (length(btrim(display_name)) > 0),
    email                 citext,
    phone                 text,
    password_hash         text        NOT NULL,
    status                text        NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','DISABLED')),
    must_change_password  boolean     NOT NULL DEFAULT true,
    failed_login_count    integer     NOT NULL DEFAULT 0 CHECK (failed_login_count >= 0),
    locked_until          timestamptz,
    mfa_enabled           boolean     NOT NULL DEFAULT false,
    last_login_at         timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    version               integer     NOT NULL DEFAULT 0
);
CREATE TRIGGER trg_app_user_touch BEFORE UPDATE ON app_user FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE permission (
    code        text PRIMARY KEY CHECK (code ~ '^[a-z]+(\.[a-z_]+)+$'),
    module      text NOT NULL,
    description text NOT NULL
);

CREATE TABLE role (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code        text    NOT NULL UNIQUE CHECK (code ~ '^[A-Z_]{2,30}$'),
    name        text    NOT NULL,
    description text    NOT NULL DEFAULT '',
    is_system   boolean NOT NULL DEFAULT false,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE role_permission (
    role_id         uuid NOT NULL REFERENCES role(id) ON DELETE CASCADE,
    permission_code text NOT NULL REFERENCES permission(code),
    PRIMARY KEY (role_id, permission_code)
);

CREATE TABLE user_role_assignment (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     uuid NOT NULL REFERENCES app_user(id),
    role_id     uuid NOT NULL REFERENCES role(id),
    location_id uuid REFERENCES location(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    created_by  uuid REFERENCES app_user(id),
    UNIQUE NULLS NOT DISTINCT (user_id, role_id, location_id)
);
CREATE INDEX ix_ura_user ON user_role_assignment(user_id);

CREATE TABLE audit_log (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    timestamptz NOT NULL DEFAULT now(),
    actor_user_id  uuid,
    actor_username text,
    action         text        NOT NULL,
    entity_type    text        NOT NULL,
    entity_id      text,
    location_id    uuid,
    detail         jsonb       NOT NULL DEFAULT '{}'::jsonb,
    correlation_id text,
    client_ip      inet
);
CREATE INDEX ix_audit_entity ON audit_log(entity_type, entity_id, occurred_at DESC);
CREATE INDEX ix_audit_actor  ON audit_log(actor_user_id, occurred_at DESC);

CREATE FUNCTION audit_log_block_mutation() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only (% blocked)', TG_OP USING ERRCODE = 'restrict_violation';
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_audit_no_update_delete BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_block_mutation();
CREATE TRIGGER trg_audit_no_truncate BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_block_mutation();

CREATE TABLE feature_flag (
    key         text PRIMARY KEY CHECK (key ~ '^[a-z_.]+$'),
    enabled     boolean NOT NULL DEFAULT false,
    description text    NOT NULL,
    updated_at  timestamptz NOT NULL DEFAULT now()
);
INSERT INTO feature_flag(key, enabled, description) VALUES
 ('module.restaurant',        false, 'Restaurant/KOT workflows. Off for retail pilot.'),
 ('module.disconnected_pos',  false, 'Per-device offline POS.'),
 ('module.advanced_planning', false, 'Forecasting, open-to-buy, assortment planning.');

INSERT INTO permission(code, module, description) VALUES
 ('user.read',          'identity',  'View users and their roles'),
 ('user.manage',        'identity',  'Create, disable and reset users; assign roles'),
 ('role.read',          'identity',  'View roles and permissions'),
 ('role.manage',        'identity',  'Create and change custom roles'),
 ('location.read',      'org',       'View stores, warehouses and head office'),
 ('location.manage',    'org',       'Create and edit locations'),
 ('catalogue.read',     'catalogue', 'View products, variants and barcodes'),
 ('catalogue.write',    'catalogue', 'Create and edit products, variants, barcodes, categories, brands'),
 ('catalogue.lifecycle','catalogue', 'Activate, discontinue and archive products'),
 ('audit.read',         'audit',     'View the audit trail'),
 ('settings.manage',    'settings',  'Change business settings and feature flags');

INSERT INTO role(code, name, description, is_system) VALUES
 ('OWNER',      'Owner',          'Full access including role management', true),
 ('ADMIN',      'Administrator',  'Runs the system day to day; cannot redefine roles', true),
 ('MANAGER',    'Store manager',  'Runs a store: catalogue upkeep and oversight', true),
 ('PURCHASER',  'Purchaser',      'Maintains catalogue and purchasing', true),
 ('WAREHOUSE',  'Warehouse staff','Receives, stores and dispatches stock', true),
 ('CASHIER',    'Cashier',        'Bills customers at the counter', true),
 ('ACCOUNTANT', 'Accountant',     'Reads catalogue and accounts', true),
 ('AUDITOR',    'Auditor',        'Read-only review including audit trail', true);

INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r CROSS JOIN permission p WHERE r.code = 'OWNER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN
 ('user.read','user.manage','role.read','location.read','location.manage','catalogue.read','catalogue.write','catalogue.lifecycle','audit.read','settings.manage')
WHERE r.code = 'ADMIN';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('location.read','catalogue.read','catalogue.write','catalogue.lifecycle') WHERE r.code = 'MANAGER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('location.read','catalogue.read','catalogue.write') WHERE r.code = 'PURCHASER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('location.read','catalogue.read') WHERE r.code IN ('WAREHOUSE','CASHIER','ACCOUNTANT');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('user.read','role.read','location.read','catalogue.read','audit.read') WHERE r.code = 'AUDITOR';
