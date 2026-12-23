-- Phase 4: customers, tills and shifts, sales (POS), payments, returns and customer receipts.

INSERT INTO permission(code, module, description) VALUES
 ('customer.read',        'sales', 'View customers'),
 ('customer.manage',      'sales', 'Create and edit customers'),
 ('sale.create',          'sales', 'Bill customers at the counter'),
 ('sale.read',            'sales', 'View sales and returns'),
 ('sale.return',          'sales', 'Take returns against sales'),
 ('sale.price_override',  'sales', 'Sell below the standard selling price'),
 ('sale.discount_override','sales','Give discounts above the cashier limit'),
 ('sale.return_override', 'sales', 'Accept returns after the return window'),
 ('till.operate',         'sales', 'Open and close your own till shift'),
 ('till.manage',          'sales', 'Manage tills and any shift; cash pay-in/out; see expected cash');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'sales' WHERE r.code IN ('OWNER','ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('customer.read','customer.manage','sale.create','sale.read','sale.return','till.operate') WHERE r.code = 'CASHIER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('customer.read','sale.read') WHERE r.code IN ('ACCOUNTANT','AUDITOR');

CREATE TABLE customer (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL REFERENCES org_entity(id),
    name         text NOT NULL CHECK (length(btrim(name)) > 0),
    phone        text CHECK (phone IS NULL OR phone ~ '^[0-9+][0-9 -]{5,18}$'),
    email        citext,
    gstin        text CHECK (gstin IS NULL OR gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    state_code   char(2) CHECK (state_code IS NULL OR state_code ~ '^[0-9]{2}$'),
    address      text,
    credit_limit numeric(14,2) NOT NULL DEFAULT 0 CHECK (credit_limit >= 0),   -- 0 = no credit sales allowed
    is_active    boolean NOT NULL DEFAULT true,
    marketing_consent boolean NOT NULL DEFAULT false,
    consent_recorded_at timestamptz,
    version      integer NOT NULL DEFAULT 0,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, entity_id),
    CHECK (gstin IS NULL OR state_code IS NULL OR substr(gstin,1,2) = state_code),
    CHECK (NOT marketing_consent OR consent_recorded_at IS NOT NULL)
);
CREATE UNIQUE INDEX ux_customer_phone ON customer(entity_id, phone) WHERE phone IS NOT NULL;
CREATE TRIGGER trg_customer_touch BEFORE UPDATE ON customer FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE till (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    code        text NOT NULL CHECK (code ~ '^[A-Za-z0-9_-]{1,20}$'),
    name        text NOT NULL,
    is_active   boolean NOT NULL DEFAULT true,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (location_id, code), UNIQUE (id, entity_id)
);
CREATE TABLE till_shift (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid NOT NULL,
    till_id       uuid NOT NULL REFERENCES till(id),
    location_id   uuid NOT NULL,
    opened_by     uuid NOT NULL REFERENCES app_user(id),
    opened_at     timestamptz NOT NULL DEFAULT now(),
    opening_float numeric(14,2) NOT NULL CHECK (opening_float >= 0),
    status        text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','CLOSED')),
    closed_by     uuid REFERENCES app_user(id),
    closed_at     timestamptz,
    counted_cash  numeric(14,2) CHECK (counted_cash IS NULL OR counted_cash >= 0),
    expected_cash numeric(14,2),
    variance      numeric(14,2),
    close_note    text,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (id, entity_id),
    CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL AND counted_cash IS NOT NULL AND expected_cash IS NOT NULL))
);
CREATE UNIQUE INDEX ux_one_open_shift_per_till ON till_shift(till_id) WHERE status = 'OPEN';
CREATE TABLE shift_cash_movement (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    shift_id  uuid NOT NULL REFERENCES till_shift(id),
    kind      text NOT NULL CHECK (kind IN ('PAY_IN','PAY_OUT')),
    amount    numeric(14,2) NOT NULL CHECK (amount > 0),
    reason    text NOT NULL CHECK (length(btrim(reason)) >= 3),
    created_by uuid REFERENCES app_user(id),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE sale (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL,
    location_id  uuid NOT NULL,
    shift_id     uuid NOT NULL REFERENCES till_shift(id),
    invoice_no   text NOT NULL,
    sold_at      timestamptz NOT NULL DEFAULT now(),
    customer_id  uuid,
    intra_state  boolean NOT NULL,
    taxable      numeric(14,2) NOT NULL CHECK (taxable >= 0),
    cgst numeric(14,2) NOT NULL, sgst numeric(14,2) NOT NULL, igst numeric(14,2) NOT NULL, cess numeric(14,2) NOT NULL,
    discount_total numeric(14,2) NOT NULL DEFAULT 0 CHECK (discount_total >= 0),
    round_off    numeric(6,2) NOT NULL DEFAULT 0,
    total        numeric(14,2) NOT NULL CHECK (total >= 0),
    tendered     numeric(14,2) NOT NULL DEFAULT 0,
    change_given numeric(14,2) NOT NULL DEFAULT 0 CHECK (change_given >= 0),
    cashier_id   uuid NOT NULL REFERENCES app_user(id),
    idempotency_key text UNIQUE,
    notes        text NOT NULL DEFAULT '',
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (customer_id, entity_id) REFERENCES customer(id, entity_id),
    UNIQUE (entity_id, invoice_no), UNIQUE (id, entity_id),
    CHECK (total = taxable + cgst + sgst + igst + cess + round_off)
);
CREATE INDEX ix_sale_loc_date ON sale(location_id, sold_at DESC);
CREATE INDEX ix_sale_customer ON sale(customer_id) WHERE customer_id IS NOT NULL;

CREATE TABLE sale_line (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    sale_id      uuid NOT NULL REFERENCES sale(id),
    line_no      integer NOT NULL CHECK (line_no > 0),
    variant_id   uuid NOT NULL REFERENCES product_variant(id),
    batch_id     uuid REFERENCES batch(id),
    quantity     numeric(18,3) NOT NULL CHECK (quantity > 0),
    unit_mrp     numeric(12,2),
    unit_price   numeric(14,4) NOT NULL CHECK (unit_price >= 0),     -- tax-inclusive selling price per unit
    discount     numeric(14,2) NOT NULL DEFAULT 0 CHECK (discount >= 0),
    line_total   numeric(14,2) NOT NULL CHECK (line_total >= 0),     -- tax-inclusive, after discount
    gst_rate_pct numeric(6,3) NOT NULL, cess_rate_pct numeric(6,3) NOT NULL,
    taxable numeric(14,2) NOT NULL, cgst numeric(14,2) NOT NULL, sgst numeric(14,2) NOT NULL, igst numeric(14,2) NOT NULL, cess numeric(14,2) NOT NULL,
    unit_cost    numeric(14,4) NOT NULL,
    ledger_id    bigint REFERENCES stock_ledger(id),
    returned_qty numeric(18,3) NOT NULL DEFAULT 0,
    ret_total numeric(14,2) NOT NULL DEFAULT 0, ret_taxable numeric(14,2) NOT NULL DEFAULT 0,
    ret_cgst numeric(14,2) NOT NULL DEFAULT 0, ret_sgst numeric(14,2) NOT NULL DEFAULT 0, ret_igst numeric(14,2) NOT NULL DEFAULT 0, ret_cess numeric(14,2) NOT NULL DEFAULT 0,
    UNIQUE (sale_id, line_no),
    CONSTRAINT cannot_return_more_than_sold CHECK (returned_qty >= 0 AND returned_qty <= quantity AND ret_total <= line_total)
);
CREATE TABLE sale_payment (
    id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    sale_id    uuid NOT NULL REFERENCES sale(id),
    method     text NOT NULL CHECK (method IN ('CASH','UPI','CARD','CREDIT','STORE_CREDIT')),
    amount     numeric(14,2) NOT NULL CHECK (amount > 0),
    reference  text,
    verification text NOT NULL DEFAULT 'NONE' CHECK (verification IN ('NONE','MANUAL_CONFIRMED_BY_CASHIER')),
    CHECK (method NOT IN ('UPI','CARD') OR (reference IS NOT NULL AND length(btrim(reference)) >= 4 AND verification = 'MANUAL_CONFIRMED_BY_CASHIER'))
);

CREATE TABLE sale_return (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL,
    location_id   uuid NOT NULL,
    sale_id      uuid NOT NULL REFERENCES sale(id),
    shift_id     uuid REFERENCES till_shift(id),
    credit_note_no text NOT NULL,
    returned_at  timestamptz NOT NULL DEFAULT now(),
    reason       text NOT NULL CHECK (length(btrim(reason)) >= 3),
    refund_method text NOT NULL CHECK (refund_method IN ('CASH','UPI','STORE_CREDIT','REDUCE_DUES')),
    refund_reference text,
    total        numeric(14,2) NOT NULL CHECK (total > 0),
    created_by   uuid NOT NULL REFERENCES app_user(id),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, credit_note_no),
    CHECK (refund_method <> 'CASH' OR shift_id IS NOT NULL)
);
CREATE TABLE sale_return_line (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id    uuid NOT NULL REFERENCES sale_return(id),
    sale_line_id uuid NOT NULL REFERENCES sale_line(id),
    quantity     numeric(18,3) NOT NULL CHECK (quantity > 0),
    disposition  text NOT NULL CHECK (disposition IN ('RESTOCK','DAMAGED')),
    total        numeric(14,2) NOT NULL CHECK (total >= 0),
    ledger_id    bigint REFERENCES stock_ledger(id)
);
CREATE TABLE customer_receipt (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    customer_id uuid NOT NULL,
    location_id uuid NOT NULL,
    shift_id    uuid REFERENCES till_shift(id),
    receipt_no  text NOT NULL,
    amount      numeric(14,2) NOT NULL CHECK (amount > 0),
    method      text NOT NULL CHECK (method IN ('CASH','UPI','CARD')),
    reference   text,
    received_at timestamptz NOT NULL DEFAULT now(),
    created_by  uuid REFERENCES app_user(id),
    FOREIGN KEY (customer_id, entity_id) REFERENCES customer(id, entity_id),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, receipt_no),
    CHECK (method <> 'CASH' OR shift_id IS NOT NULL),
    CHECK (method = 'CASH' OR (reference IS NOT NULL AND length(btrim(reference)) >= 4))
);

-- Sales are immutable once written: corrections are returns/credit notes.
CREATE FUNCTION sale_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'completed sales cannot be changed or deleted: take a return instead' USING ERRCODE = '55000'; END $$;
CREATE TRIGGER trg_sale_immutable BEFORE UPDATE OR DELETE ON sale FOR EACH ROW EXECUTE FUNCTION sale_immutable();
CREATE TRIGGER trg_sale_payment_immutable BEFORE UPDATE OR DELETE ON sale_payment FOR EACH ROW EXECUTE FUNCTION sale_immutable();
CREATE FUNCTION sale_line_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN RAISE EXCEPTION 'sale lines cannot be deleted' USING ERRCODE = '55000'; END IF;
  IF NEW.quantity <> OLD.quantity OR NEW.line_total <> OLD.line_total OR NEW.taxable <> OLD.taxable OR NEW.variant_id <> OLD.variant_id OR NEW.sale_id <> OLD.sale_id THEN
    RAISE EXCEPTION 'sale line amounts are fixed; only return counters may change' USING ERRCODE = '55000'; END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER trg_sale_line_guard BEFORE UPDATE OR DELETE ON sale_line FOR EACH ROW EXECUTE FUNCTION sale_line_guard();
