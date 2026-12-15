-- Phase 2: inventory ledger. The ledger is the source of truth; stock_balance is a locked, constraint-guarded projection
-- maintained in the same transaction. Rows are never updated or deleted: mistakes are reversed by an opposite movement.

INSERT INTO permission(code, module, description) VALUES
 ('inventory.read',    'inventory', 'View stock levels, valuation and the stock ledger'),
 ('inventory.opening', 'inventory', 'Enter opening stock'),
 ('inventory.adjust',  'inventory', 'Post stock adjustments and write-offs with a reason'),
 ('inventory.reverse', 'inventory', 'Reverse a posted stock movement'),
 ('inventory.reserve', 'inventory', 'Reserve and release stock');

INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r CROSS JOIN permission p WHERE r.code = 'OWNER' AND p.module = 'inventory';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'inventory' WHERE r.code IN ('ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('inventory.read','inventory.adjust','inventory.opening','inventory.reserve') WHERE r.code = 'WAREHOUSE';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('inventory.read','inventory.reserve') WHERE r.code = 'CASHIER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code = 'inventory.read' WHERE r.code IN ('PURCHASER','ACCOUNTANT','AUDITOR');

CREATE TABLE batch (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    variant_id  uuid NOT NULL,
    batch_no    text NOT NULL CHECK (length(btrim(batch_no)) BETWEEN 1 AND 60),
    mfg_date    date,
    expiry_date date,
    mrp         numeric(12,2) CHECK (mrp IS NULL OR mrp >= 0),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    UNIQUE (id, entity_id),
    UNIQUE NULLS NOT DISTINCT (variant_id, batch_no, mrp),
    CHECK (expiry_date IS NULL OR mfg_date IS NULL OR expiry_date >= mfg_date)
);
CREATE INDEX ix_batch_expiry ON batch(entity_id, expiry_date) WHERE expiry_date IS NOT NULL;

CREATE TABLE stock_balance (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    variant_id  uuid NOT NULL,
    batch_id    uuid,
    on_hand     numeric(18,3) NOT NULL DEFAULT 0 CHECK (on_hand >= 0),
    reserved    numeric(18,3) NOT NULL DEFAULT 0 CHECK (reserved >= 0),
    avg_cost    numeric(18,4) NOT NULL DEFAULT 0 CHECK (avg_cost >= 0),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    FOREIGN KEY (batch_id, entity_id) REFERENCES batch(id, entity_id),
    UNIQUE NULLS NOT DISTINCT (location_id, variant_id, batch_id),
    CONSTRAINT reserved_within_on_hand CHECK (reserved <= on_hand)   -- the database itself refuses to oversell
);
CREATE INDEX ix_balance_variant ON stock_balance(variant_id);

CREATE TABLE stock_ledger (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entity_id       uuid NOT NULL,
    location_id     uuid NOT NULL,
    variant_id      uuid NOT NULL,
    batch_id        uuid,
    movement_type   text NOT NULL CHECK (movement_type IN
        ('OPENING','PURCHASE_RECEIPT','PURCHASE_RETURN','SALE','SALE_RETURN','ADJUSTMENT','WRITE_OFF',
         'TRANSFER_OUT','TRANSFER_IN','COUNT_ADJUST','REPACK_OUT','REPACK_IN','REVERSAL')),
    quantity_delta  numeric(18,3) NOT NULL CHECK (quantity_delta <> 0),
    unit_cost       numeric(18,4) CHECK (unit_cost IS NULL OR unit_cost >= 0),
    reason          text,
    reference_type  text,
    reference_id    text,
    reverses_id     bigint UNIQUE REFERENCES stock_ledger(id),    -- a movement can be reversed at most once
    idempotency_key text UNIQUE,
    posted_by       uuid REFERENCES app_user(id),
    posted_at       timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    FOREIGN KEY (batch_id, entity_id) REFERENCES batch(id, entity_id),
    CONSTRAINT direction_matches_type CHECK (
        movement_type = 'REVERSAL'
        OR (movement_type IN ('OPENING','PURCHASE_RECEIPT','SALE_RETURN','TRANSFER_IN','REPACK_IN') AND quantity_delta > 0)
        OR (movement_type IN ('PURCHASE_RETURN','SALE','WRITE_OFF','TRANSFER_OUT','REPACK_OUT') AND quantity_delta < 0)
        OR movement_type IN ('ADJUSTMENT','COUNT_ADJUST')),
    CONSTRAINT reversal_has_target CHECK ((movement_type = 'REVERSAL') = (reverses_id IS NOT NULL)),
    CONSTRAINT reason_for_manual CHECK (movement_type NOT IN ('ADJUSTMENT','WRITE_OFF','REVERSAL','COUNT_ADJUST') OR length(btrim(coalesce(reason,''))) >= 3)
);
CREATE INDEX ix_ledger_variant_loc ON stock_ledger(variant_id, location_id, id DESC);
CREATE INDEX ix_ledger_ref ON stock_ledger(reference_type, reference_id);

CREATE FUNCTION stock_ledger_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'stock_ledger is append-only: post a reversal instead' USING ERRCODE = '55000'; END $$;
CREATE TRIGGER trg_stock_ledger_no_change BEFORE UPDATE OR DELETE ON stock_ledger FOR EACH ROW EXECUTE FUNCTION stock_ledger_immutable();
CREATE TRIGGER trg_stock_ledger_no_truncate BEFORE TRUNCATE ON stock_ledger FOR EACH STATEMENT EXECUTE FUNCTION stock_ledger_immutable();

-- Cost layers for FIFO valuation. Weighted-average cost lives on stock_balance; both are maintained together.
CREATE TABLE stock_layer (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ledger_id     bigint NOT NULL REFERENCES stock_ledger(id),
    location_id   uuid NOT NULL REFERENCES location(id),
    variant_id    uuid NOT NULL REFERENCES product_variant(id),
    batch_id      uuid REFERENCES batch(id),
    received_at   timestamptz NOT NULL,
    qty_original  numeric(18,3) NOT NULL CHECK (qty_original > 0),
    qty_remaining numeric(18,3) NOT NULL CHECK (qty_remaining >= 0 AND qty_remaining <= qty_original),
    unit_cost     numeric(18,4) NOT NULL CHECK (unit_cost >= 0)
);
CREATE INDEX ix_layer_fifo ON stock_layer(location_id, variant_id, received_at, id) WHERE qty_remaining > 0;

CREATE TABLE stock_reservation (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id      uuid NOT NULL,
    location_id    uuid NOT NULL,
    variant_id     uuid NOT NULL,
    batch_id       uuid,
    quantity       numeric(18,3) NOT NULL CHECK (quantity > 0),
    status         text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','RELEASED','CONSUMED','EXPIRED')),
    reference_type text,
    reference_id   text,
    expires_at     timestamptz,
    created_by     uuid REFERENCES app_user(id),
    created_at     timestamptz NOT NULL DEFAULT now(),
    closed_at      timestamptz,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id),
    FOREIGN KEY (batch_id, entity_id) REFERENCES batch(id, entity_id)
);
CREATE INDEX ix_reservation_active ON stock_reservation(location_id, variant_id) WHERE status = 'ACTIVE';

-- Reconciliation: the projection must always equal the sum of the ledger. Any row returned is a defect.
CREATE VIEW v_stock_reconciliation AS
SELECT b.location_id, b.variant_id, b.batch_id, b.on_hand,
       COALESCE((SELECT sum(l.quantity_delta) FROM stock_ledger l
                 WHERE l.location_id = b.location_id AND l.variant_id = b.variant_id AND l.batch_id IS NOT DISTINCT FROM b.batch_id), 0) AS ledger_qty
FROM stock_balance b;
