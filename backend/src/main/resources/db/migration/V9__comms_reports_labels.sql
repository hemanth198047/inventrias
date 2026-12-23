-- Phase 6b: customer messages (outbox, sandbox provider only), scheduled reports, reorder rules.
INSERT INTO permission(code, module, description) VALUES
 ('comms.read',     'comms',    'View queued and sent messages'),
 ('comms.send',     'comms',    'Queue messages to customers'),
 ('comms.manage',   'comms',    'Run the message dispatcher'),
 ('report.manage',  'reports',  'Create and run scheduled reports'),
 ('report.read',    'reports',  'View report runs'),
 ('label.print',    'labels',   'Generate shelf and product labels'),
 ('reorder.manage', 'planning', 'Set reorder rules'),
 ('reorder.read',   'planning', 'View reorder suggestions');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module IN ('comms','reports','labels','planning') WHERE r.code IN ('OWNER','ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('label.print','reorder.read','report.read') WHERE r.code IN ('WAREHOUSE','PURCHASER','ACCOUNTANT');

CREATE TABLE message_outbox (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL REFERENCES org_entity(id),
    customer_id  uuid,
    channel      text NOT NULL CHECK (channel IN ('SMS','WHATSAPP','EMAIL')),
    purpose      text NOT NULL CHECK (purpose IN ('TRANSACTIONAL','MARKETING')),
    to_address   text,
    subject      text NOT NULL DEFAULT '',
    body         text NOT NULL CHECK (length(btrim(body)) > 0),
    status       text NOT NULL DEFAULT 'QUEUED' CHECK (status IN ('QUEUED','SANDBOX_ACCEPTED','SENT','FAILED','SUPPRESSED')),
    reason       text,                              -- why suppressed or failed
    provider     text,                              -- name of the provider that handled it; 'sandbox' never reaches a real person
    attempts     integer NOT NULL DEFAULT 0,
    available_at timestamptz NOT NULL DEFAULT now(),
    dedupe_key   text,
    created_by   uuid REFERENCES app_user(id),
    created_at   timestamptz NOT NULL DEFAULT now(),
    handled_at   timestamptz,
    FOREIGN KEY (customer_id, entity_id) REFERENCES customer(id, entity_id),
    CHECK (status <> 'SUPPRESSED' OR reason IS NOT NULL),
    CHECK (status <> 'SANDBOX_ACCEPTED' OR provider = 'sandbox')
);
CREATE UNIQUE INDEX ux_outbox_dedupe ON message_outbox(entity_id, dedupe_key) WHERE dedupe_key IS NOT NULL;
CREATE INDEX ix_outbox_due ON message_outbox(available_at) WHERE status = 'QUEUED';

CREATE TABLE scheduled_report (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    name        text NOT NULL CHECK (length(btrim(name)) > 0),
    kind        text NOT NULL CHECK (kind IN ('SALES_SUMMARY','STOCK_VALUATION','LOW_STOCK')),
    frequency   text NOT NULL CHECK (frequency IN ('DAILY','WEEKLY','MONTHLY')),
    location_id uuid,
    recipients  text NOT NULL DEFAULT '',          -- comma separated email addresses
    next_run_at timestamptz NOT NULL,
    last_run_at timestamptz,
    is_active   boolean NOT NULL DEFAULT true,
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, name)
);
CREATE TABLE report_run (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    report_id   uuid NOT NULL REFERENCES scheduled_report(id),
    started_at  timestamptz NOT NULL DEFAULT now(),
    status      text NOT NULL CHECK (status IN ('OK','FAILED')),
    row_count   integer NOT NULL DEFAULT 0,
    csv         text,
    error       text
);
CREATE INDEX ix_report_run ON report_run(report_id, started_at DESC);

CREATE TABLE reorder_rule (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    variant_id  uuid NOT NULL,
    location_id uuid NOT NULL,
    min_qty     numeric(18,3) NOT NULL CHECK (min_qty >= 0),       -- reorder when available falls to this or below
    target_qty  numeric(18,3) NOT NULL,                             -- order up to this
    updated_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (variant_id, location_id),
    CHECK (target_qty > min_qty)
);
