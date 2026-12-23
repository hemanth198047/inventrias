-- Phase 6a: promotions (percentage / amount off, optional quantity threshold) and loyalty points (append-only ledger).
INSERT INTO permission(code, module, description) VALUES
 ('pricing.manage', 'pricing', 'Create and change promotions'),
 ('pricing.read',   'pricing', 'View promotions and price quotes'),
 ('loyalty.read',   'loyalty', 'View loyalty balances'),
 ('loyalty.redeem', 'loyalty', 'Redeem loyalty points into store credit'),
 ('loyalty.manage', 'loyalty', 'Adjust loyalty points manually');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module IN ('pricing','loyalty') WHERE r.code IN ('OWNER','ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('pricing.read','loyalty.read','loyalty.redeem') WHERE r.code = 'CASHIER';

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
 (p_entity,'5420','Electricity and utilities','EXPENSE',false),(p_entity,'5430','Transport and delivery','EXPENSE',false),(p_entity,'5440','Loyalty rewards','EXPENSE',true),
 (p_entity,'5900','Other expenses','EXPENSE',false)
ON CONFLICT (entity_id, code) DO NOTHING;
$$;
SELECT seed_chart_of_accounts(id) FROM org_entity;

CREATE TABLE promotion (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    name        text NOT NULL CHECK (length(btrim(name)) > 0),
    kind        text NOT NULL CHECK (kind IN ('PERCENT_OFF','AMOUNT_OFF')),         -- AMOUNT_OFF is per unit
    value       numeric(12,2) NOT NULL CHECK (value > 0),
    variant_id  uuid REFERENCES product_variant(id),                                -- NULL = every item
    location_id uuid,                                                               -- NULL = every location
    min_qty     numeric(18,3) NOT NULL DEFAULT 1 CHECK (min_qty > 0),
    valid_from  date NOT NULL,
    valid_to    date NOT NULL,
    is_active   boolean NOT NULL DEFAULT true,
    version     integer NOT NULL DEFAULT 0,
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    CHECK (valid_to >= valid_from),
    CHECK (kind <> 'PERCENT_OFF' OR value <= 100)
);
CREATE INDEX ix_promotion_active ON promotion(entity_id, valid_from, valid_to) WHERE is_active;
CREATE TRIGGER trg_promotion_touch BEFORE UPDATE ON promotion FOR EACH ROW EXECUTE FUNCTION touch_updated_at();
ALTER TABLE sale_line ADD COLUMN promotion_id uuid REFERENCES promotion(id);

CREATE TABLE loyalty_ledger (
    id          bigserial PRIMARY KEY,
    entity_id   uuid NOT NULL,
    customer_id uuid NOT NULL,
    kind        text NOT NULL CHECK (kind IN ('EARN','REDEEM','REVERSAL','ADJUST')),
    points      integer NOT NULL CHECK (points <> 0),
    sale_id     uuid REFERENCES sale(id),
    note        text NOT NULL DEFAULT '',
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (customer_id, entity_id) REFERENCES customer(id, entity_id),
    CHECK ((kind = 'EARN' AND points > 0) OR (kind = 'REDEEM' AND points < 0) OR (kind = 'REVERSAL' AND points < 0) OR kind = 'ADJUST')
);
CREATE UNIQUE INDEX ux_loyalty_one_earn_per_sale ON loyalty_ledger(sale_id) WHERE kind = 'EARN';
CREATE INDEX ix_loyalty_customer ON loyalty_ledger(customer_id, id);
CREATE FUNCTION loyalty_ledger_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'loyalty_ledger is append-only; post a reversal or adjustment instead'; END $$;
CREATE TRIGGER trg_loyalty_no_update BEFORE UPDATE OR DELETE ON loyalty_ledger FOR EACH ROW EXECUTE FUNCTION loyalty_ledger_immutable();
CREATE TRIGGER trg_loyalty_no_truncate BEFORE TRUNCATE ON loyalty_ledger FOR EACH STATEMENT EXECUTE FUNCTION loyalty_ledger_immutable();
