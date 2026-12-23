-- Phase 5: transfers (with in-transit), stock counts, serial/IMEI units, stock conversion (repack/assemble) and BOMs.

INSERT INTO permission(code, module, description) VALUES
 ('transfer.read',    'stock_ops', 'View stock transfers'),
 ('transfer.create',  'stock_ops', 'Create and send stock transfers'),
 ('transfer.receive', 'stock_ops', 'Receive stock transfers at the destination'),
 ('count.run',        'stock_ops', 'Start stock counts and enter counted quantities'),
 ('count.approve',    'stock_ops', 'Approve a stock count and post its adjustments'),
 ('conversion.post',  'stock_ops', 'Repack or assemble stock'),
 ('bom.manage',       'stock_ops', 'Maintain bills of materials'),
 ('serial.read',      'stock_ops', 'Look up serial / IMEI units and warranty');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'stock_ops' WHERE r.code IN ('OWNER','ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('transfer.read','transfer.create','transfer.receive','count.run','conversion.post','serial.read') WHERE r.code = 'WAREHOUSE';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('transfer.read','serial.read') WHERE r.code IN ('ACCOUNTANT','AUDITOR','CASHIER','PURCHASER');

CREATE OR REPLACE FUNCTION seed_chart_of_accounts(p_entity uuid) RETURNS void LANGUAGE sql AS $$
INSERT INTO account(entity_id, code, name, type, is_system) VALUES
 (p_entity,'1000','Cash in hand','ASSET',true),(p_entity,'1010','Bank','ASSET',true),(p_entity,'1020','UPI collections (unsettled)','ASSET',true),
 (p_entity,'1030','Card collections (unsettled)','ASSET',true),(p_entity,'1100','Customer receivables','ASSET',true),(p_entity,'1200','Inventory','ASSET',true),
 (p_entity,'1210','Inventory in transit','ASSET',true),(p_entity,'1300','Input GST','ASSET',true),
 (p_entity,'2000','Supplier payables','LIABILITY',true),(p_entity,'2100','Output GST','LIABILITY',true),(p_entity,'2200','Customer store credit','LIABILITY',true),
 (p_entity,'3000','Owner equity / opening balances','EQUITY',true),
 (p_entity,'4000','Sales','INCOME',true),(p_entity,'4100','Sales returns','INCOME',true),(p_entity,'4900','Other income','INCOME',true),
 (p_entity,'5000','Cost of goods sold','EXPENSE',true),(p_entity,'5100','Stock losses and adjustments','EXPENSE',true),(p_entity,'5200','Cash over / short','EXPENSE',true),
 (p_entity,'5300','Round-off','EXPENSE',true),(p_entity,'5400','Rent','EXPENSE',false),(p_entity,'5410','Salaries and wages','EXPENSE',false),
 (p_entity,'5420','Electricity and utilities','EXPENSE',false),(p_entity,'5430','Transport and delivery','EXPENSE',false),(p_entity,'5900','Other expenses','EXPENSE',false)
ON CONFLICT (entity_id, code) DO NOTHING;
$$;
SELECT seed_chart_of_accounts(id) FROM org_entity;

-- transfers --
CREATE TABLE stock_transfer (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL,
    number       text NOT NULL,
    from_location uuid NOT NULL,
    to_location  uuid NOT NULL,
    status       text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','IN_TRANSIT','RECEIVED','CANCELLED')),
    notes        text NOT NULL DEFAULT '',
    created_by   uuid REFERENCES app_user(id),
    sent_by      uuid REFERENCES app_user(id), sent_at timestamptz,
    received_by  uuid REFERENCES app_user(id), received_at timestamptz,
    version      integer NOT NULL DEFAULT 0,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (from_location, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (to_location, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, number),
    CHECK (from_location <> to_location),
    CHECK (status NOT IN ('IN_TRANSIT','RECEIVED') OR sent_at IS NOT NULL),
    CHECK (status <> 'RECEIVED' OR received_at IS NOT NULL)
);
CREATE TRIGGER trg_transfer_touch BEFORE UPDATE ON stock_transfer FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
CREATE TABLE stock_transfer_line (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    transfer_id uuid NOT NULL REFERENCES stock_transfer(id),
    variant_id  uuid NOT NULL REFERENCES product_variant(id),
    batch_id    uuid REFERENCES batch(id),
    qty_sent    numeric(18,3) NOT NULL CHECK (qty_sent > 0),
    qty_received numeric(18,3) CHECK (qty_received IS NULL OR (qty_received >= 0 AND qty_received <= qty_sent)),
    unit_cost   numeric(14,4),
    out_ledger_id bigint REFERENCES stock_ledger(id),
    in_ledger_id  bigint REFERENCES stock_ledger(id),
    short_reason text,
    UNIQUE (transfer_id, variant_id, batch_id)
);

-- stock counts --
CREATE TABLE stock_count (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    number      text NOT NULL,
    status      text NOT NULL DEFAULT 'COUNTING' CHECK (status IN ('COUNTING','SUBMITTED','APPROVED','CANCELLED')),
    snapshot_ledger_id bigint NOT NULL,
    note        text NOT NULL DEFAULT '',
    started_by  uuid REFERENCES app_user(id), started_at timestamptz NOT NULL DEFAULT now(),
    submitted_at timestamptz, approved_by uuid REFERENCES app_user(id), approved_at timestamptz,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, number)
);
CREATE UNIQUE INDEX ux_one_active_count_per_location ON stock_count(location_id) WHERE status IN ('COUNTING','SUBMITTED');
CREATE TABLE stock_count_line (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    count_id    uuid NOT NULL REFERENCES stock_count(id),
    variant_id  uuid NOT NULL REFERENCES product_variant(id),
    batch_id    uuid REFERENCES batch(id),
    system_qty  numeric(18,3) NOT NULL,
    counted_qty numeric(18,3) CHECK (counted_qty IS NULL OR counted_qty >= 0),
    adjustment  numeric(18,3),
    ledger_id   bigint REFERENCES stock_ledger(id),
    UNIQUE NULLS NOT DISTINCT (count_id, variant_id, batch_id)
);

-- serial / IMEI units --
ALTER TABLE product ADD COLUMN serial_kind text CHECK (serial_kind IN ('GENERIC','IMEI'));
ALTER TABLE product ADD CONSTRAINT serial_kind_needs_serial_tracking CHECK (serial_kind IS NULL OR tracking_mode = 'SERIAL');
CREATE TABLE serial_unit (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    variant_id  uuid NOT NULL,
    serial      text NOT NULL CHECK (length(btrim(serial)) BETWEEN 3 AND 40),
    status      text NOT NULL DEFAULT 'IN_STOCK' CHECK (status IN ('IN_STOCK','SOLD','DAMAGED','WRITTEN_OFF')),
    location_id uuid,
    cost        numeric(14,4) NOT NULL DEFAULT 0 CHECK (cost >= 0),
    received_ledger_id bigint REFERENCES stock_ledger(id),
    sale_line_id uuid REFERENCES sale_line(id),
    sold_at     timestamptz,
    warranty_until date,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    version     integer NOT NULL DEFAULT 0,
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    UNIQUE (entity_id, serial),                                    -- a serial exists once in the business
    CHECK ((status = 'IN_STOCK') = (location_id IS NOT NULL)),
    CHECK ((status = 'SOLD') = (sale_line_id IS NOT NULL))
);
CREATE INDEX ix_serial_variant ON serial_unit(variant_id, status);
CREATE TRIGGER trg_serial_touch BEFORE UPDATE ON serial_unit FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
ALTER TABLE sale_line ADD COLUMN serial_ids uuid[];

-- conversions and BOMs --
CREATE TABLE bom (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    name        text NOT NULL CHECK (length(btrim(name)) > 0),
    output_variant uuid NOT NULL REFERENCES product_variant(id),
    output_qty  numeric(18,3) NOT NULL CHECK (output_qty > 0),
    is_active   boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (entity_id, name)
);
CREATE TABLE bom_line (
    bom_id      uuid NOT NULL REFERENCES bom(id) ON DELETE CASCADE,
    component_variant uuid NOT NULL REFERENCES product_variant(id),
    quantity    numeric(18,3) NOT NULL CHECK (quantity > 0),
    PRIMARY KEY (bom_id, component_variant)
);
CREATE TABLE stock_conversion (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    number      text NOT NULL,
    kind        text NOT NULL CHECK (kind IN ('REPACK','ASSEMBLE')),
    bom_id      uuid REFERENCES bom(id),
    wastage_qty numeric(18,3) NOT NULL DEFAULT 0 CHECK (wastage_qty >= 0),
    total_cost  numeric(14,2) NOT NULL,
    note        text NOT NULL DEFAULT '',
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, number)
);
CREATE TABLE stock_conversion_line (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    conversion_id uuid NOT NULL REFERENCES stock_conversion(id),
    direction     text NOT NULL CHECK (direction IN ('IN','OUT')),   -- IN = consumed input, OUT = produced output
    variant_id    uuid NOT NULL REFERENCES product_variant(id),
    batch_id      uuid REFERENCES batch(id),
    quantity      numeric(18,3) NOT NULL CHECK (quantity > 0),
    basis_qty     numeric(18,6),
    unit_cost     numeric(14,4) NOT NULL,
    ledger_id     bigint REFERENCES stock_ledger(id)
);
