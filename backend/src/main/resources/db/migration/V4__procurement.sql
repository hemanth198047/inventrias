-- Phase 3: suppliers, purchase orders, goods receipt (with landed cost), supplier bills (matching) and payments.

INSERT INTO permission(code, module, description) VALUES
 ('supplier.read',     'purchasing', 'View suppliers'),
 ('supplier.manage',   'purchasing', 'Create and edit suppliers'),
 ('purchase.read',     'purchasing', 'View purchase orders, receipts, bills and payments'),
 ('purchase.create',   'purchasing', 'Raise and edit draft purchase orders'),
 ('purchase.approve',  'purchasing', 'Approve or cancel purchase orders'),
 ('purchase.receive',  'purchasing', 'Receive goods and return goods to suppliers'),
 ('purchase.bill',     'purchasing', 'Enter and match supplier bills'),
 ('purchase.pay',      'purchasing', 'Record payments to suppliers');

INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'purchasing' WHERE r.code IN ('OWNER','ADMIN');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('supplier.read','supplier.manage','purchase.read','purchase.create','purchase.receive','purchase.bill') WHERE r.code = 'PURCHASER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('supplier.read','purchase.read','purchase.create','purchase.approve','purchase.receive') WHERE r.code = 'MANAGER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('supplier.read','purchase.read','purchase.receive') WHERE r.code = 'WAREHOUSE';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('supplier.read','purchase.read','purchase.bill','purchase.pay') WHERE r.code = 'ACCOUNTANT';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('supplier.read','purchase.read') WHERE r.code = 'AUDITOR';

-- Gap-free per-year document numbers. The row lock serialises concurrent issuers; a rolled-back transaction releases its number.
CREATE TABLE document_sequence (
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    kind        text NOT NULL CHECK (kind ~ '^[A-Z]{2,6}$'),
    fiscal_year text NOT NULL CHECK (fiscal_year ~ '^[0-9]{4}-[0-9]{2}$'),
    last_value  bigint NOT NULL DEFAULT 0 CHECK (last_value >= 0),
    PRIMARY KEY (entity_id, kind, fiscal_year)
);

CREATE TABLE supplier (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id        uuid NOT NULL REFERENCES org_entity(id),
    code             citext NOT NULL CHECK (code ~ '^[A-Za-z0-9_-]{1,20}$'),
    name             text NOT NULL CHECK (length(btrim(name)) > 0),
    gstin            text CHECK (gstin IS NULL OR gstin ~ '^[0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z]$'),
    state_code       char(2) NOT NULL CHECK (state_code ~ '^[0-9]{2}$'),
    contact_name     text, phone text, email citext, address text,
    payment_terms_days integer NOT NULL DEFAULT 0 CHECK (payment_terms_days BETWEEN 0 AND 365),
    is_active        boolean NOT NULL DEFAULT true,
    version          integer NOT NULL DEFAULT 0,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (entity_id, code), UNIQUE (id, entity_id),
    CHECK (gstin IS NULL OR substr(gstin, 1, 2) = state_code)   -- the GSTIN's state prefix must match the stated state
);
CREATE UNIQUE INDEX ux_supplier_gstin ON supplier(entity_id, gstin) WHERE gstin IS NOT NULL;
CREATE TRIGGER trg_supplier_touch BEFORE UPDATE ON supplier FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE supplier_item (
    supplier_id uuid NOT NULL REFERENCES supplier(id),
    variant_id  uuid NOT NULL REFERENCES product_variant(id),
    supplier_sku text,
    last_cost   numeric(14,4) CHECK (last_cost IS NULL OR last_cost >= 0),
    lead_time_days integer CHECK (lead_time_days IS NULL OR lead_time_days >= 0),
    PRIMARY KEY (supplier_id, variant_id)
);

CREATE TABLE purchase_order (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid NOT NULL,
    location_id   uuid NOT NULL,
    supplier_id   uuid NOT NULL,
    po_number     text NOT NULL,
    status        text NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','APPROVED','PARTIALLY_RECEIVED','RECEIVED','CANCELLED','CLOSED')),
    order_date    date NOT NULL DEFAULT CURRENT_DATE,
    expected_date date,
    notes         text NOT NULL DEFAULT '',
    taxable_total numeric(14,2) NOT NULL DEFAULT 0,
    tax_total     numeric(14,2) NOT NULL DEFAULT 0,
    grand_total   numeric(14,2) NOT NULL DEFAULT 0,
    created_by    uuid REFERENCES app_user(id),
    approved_by   uuid REFERENCES app_user(id),
    approved_at   timestamptz,
    version       integer NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now(),
    updated_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (supplier_id, entity_id) REFERENCES supplier(id, entity_id),
    UNIQUE (entity_id, po_number), UNIQUE (id, entity_id),
    CHECK (expected_date IS NULL OR expected_date >= order_date),
    CHECK (status NOT IN ('APPROVED','PARTIALLY_RECEIVED','RECEIVED','CLOSED') OR approved_by IS NOT NULL)
);
CREATE TRIGGER trg_po_touch BEFORE UPDATE ON purchase_order FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE purchase_order_line (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    po_id         uuid NOT NULL REFERENCES purchase_order(id) ON DELETE CASCADE,
    line_no       integer NOT NULL CHECK (line_no > 0),
    variant_id    uuid NOT NULL REFERENCES product_variant(id),
    ordered_qty   numeric(18,3) NOT NULL CHECK (ordered_qty > 0),
    received_qty  numeric(18,3) NOT NULL DEFAULT 0 CHECK (received_qty >= 0),
    unit_cost     numeric(14,4) NOT NULL CHECK (unit_cost >= 0),
    gst_rate_pct  numeric(6,3) NOT NULL, cess_rate_pct numeric(6,3) NOT NULL,
    taxable       numeric(14,2) NOT NULL, tax_amount numeric(14,2) NOT NULL,
    UNIQUE (po_id, line_no), UNIQUE (po_id, variant_id)
);

CREATE TABLE goods_receipt (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid NOT NULL,
    location_id   uuid NOT NULL,
    supplier_id   uuid NOT NULL,
    po_id         uuid REFERENCES purchase_order(id),
    grn_number    text NOT NULL,
    received_date date NOT NULL DEFAULT CURRENT_DATE,
    supplier_ref  text,
    status        text NOT NULL DEFAULT 'POSTED' CHECK (status IN ('POSTED','REVERSED')),
    notes         text NOT NULL DEFAULT '',
    posted_by     uuid REFERENCES app_user(id),
    posted_at     timestamptz NOT NULL DEFAULT now(),
    reversed_at   timestamptz, reversed_by uuid REFERENCES app_user(id), reverse_reason text,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (supplier_id, entity_id) REFERENCES supplier(id, entity_id),
    UNIQUE (entity_id, grn_number), UNIQUE (id, entity_id),
    CHECK (status <> 'REVERSED' OR (reversed_at IS NOT NULL AND length(btrim(coalesce(reverse_reason,''))) >= 3))
);
CREATE TABLE goods_receipt_line (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    grn_id       uuid NOT NULL REFERENCES goods_receipt(id),
    po_line_id   uuid REFERENCES purchase_order_line(id),
    variant_id   uuid NOT NULL REFERENCES product_variant(id),
    batch_id     uuid REFERENCES batch(id),
    quantity     numeric(18,3) NOT NULL CHECK (quantity > 0),
    unit_cost    numeric(14,4) NOT NULL CHECK (unit_cost >= 0),
    landed_unit_cost numeric(14,4) NOT NULL CHECK (landed_unit_cost >= unit_cost),
    ledger_id    bigint REFERENCES stock_ledger(id)
);
CREATE TABLE goods_receipt_charge (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    grn_id      uuid NOT NULL REFERENCES goods_receipt(id),
    kind        text NOT NULL CHECK (kind IN ('FREIGHT','LOADING','INSURANCE','CUSTOMS','OTHER')),
    amount      numeric(14,2) NOT NULL CHECK (amount > 0),
    description text
);

CREATE TABLE supplier_bill (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id    uuid NOT NULL,
    supplier_id  uuid NOT NULL,
    grn_id       uuid REFERENCES goods_receipt(id),
    bill_number  text NOT NULL,                  -- internal number
    supplier_bill_no text NOT NULL CHECK (length(btrim(supplier_bill_no)) > 0),
    bill_date    date NOT NULL,
    due_date     date NOT NULL,
    status       text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','PART_PAID','PAID','DISPUTED','CANCELLED')),
    match_status text NOT NULL CHECK (match_status IN ('MATCHED','VARIANCE','UNMATCHED')),
    taxable      numeric(14,2) NOT NULL CHECK (taxable >= 0),
    tax_total    numeric(14,2) NOT NULL CHECK (tax_total >= 0),
    other_charges numeric(14,2) NOT NULL DEFAULT 0 CHECK (other_charges >= 0),
    round_off    numeric(6,2) NOT NULL DEFAULT 0,
    total        numeric(14,2) NOT NULL CHECK (total >= 0),
    paid         numeric(14,2) NOT NULL DEFAULT 0,
    notes        text NOT NULL DEFAULT '',
    created_by   uuid REFERENCES app_user(id),
    created_at   timestamptz NOT NULL DEFAULT now(),
    version      integer NOT NULL DEFAULT 0,
    FOREIGN KEY (supplier_id, entity_id) REFERENCES supplier(id, entity_id),
    UNIQUE (entity_id, bill_number),
    UNIQUE (supplier_id, supplier_bill_no),                          -- the same supplier invoice cannot be entered twice
    CONSTRAINT paid_within_total CHECK (paid >= 0 AND paid <= total),
    CHECK (total = taxable + tax_total + other_charges + round_off),
    CHECK (due_date >= bill_date)
);
CREATE TABLE supplier_bill_line (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    bill_id      uuid NOT NULL REFERENCES supplier_bill(id),
    grn_line_id  uuid REFERENCES goods_receipt_line(id),
    variant_id   uuid NOT NULL REFERENCES product_variant(id),
    quantity     numeric(18,3) NOT NULL CHECK (quantity > 0),
    unit_price   numeric(14,4) NOT NULL CHECK (unit_price >= 0),
    gst_rate_pct numeric(6,3) NOT NULL, cess_rate_pct numeric(6,3) NOT NULL,
    taxable      numeric(14,2) NOT NULL, cgst numeric(14,2) NOT NULL, sgst numeric(14,2) NOT NULL, igst numeric(14,2) NOT NULL, cess numeric(14,2) NOT NULL,
    variance_note text
);
CREATE UNIQUE INDEX ux_bill_line_grn ON supplier_bill_line(grn_line_id) WHERE grn_line_id IS NOT NULL;   -- one receipt line is billed once

CREATE TABLE supplier_payment (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    supplier_id uuid NOT NULL,
    pay_number  text NOT NULL,
    amount      numeric(14,2) NOT NULL CHECK (amount > 0),
    method      text NOT NULL CHECK (method IN ('CASH','BANK_TRANSFER','UPI','CHEQUE','OTHER')),
    reference   text,
    paid_on     date NOT NULL DEFAULT CURRENT_DATE,
    note        text NOT NULL DEFAULT '',
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    idempotency_key text UNIQUE,
    FOREIGN KEY (supplier_id, entity_id) REFERENCES supplier(id, entity_id),
    UNIQUE (entity_id, pay_number)
);
CREATE TABLE supplier_payment_allocation (
    payment_id uuid NOT NULL REFERENCES supplier_payment(id),
    bill_id    uuid NOT NULL REFERENCES supplier_bill(id),
    amount     numeric(14,2) NOT NULL CHECK (amount > 0),
    PRIMARY KEY (payment_id, bill_id)
);
CREATE TABLE purchase_return (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    return_number text NOT NULL,
    reason      text NOT NULL CHECK (length(btrim(reason)) >= 3),
    credit_amount numeric(14,2) NOT NULL CHECK (credit_amount >= 0),
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    FOREIGN KEY (supplier_id, entity_id) REFERENCES supplier(id, entity_id),
    UNIQUE (entity_id, return_number)
);
CREATE TABLE purchase_return_line (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    return_id uuid NOT NULL REFERENCES purchase_return(id),
    variant_id uuid NOT NULL REFERENCES product_variant(id),
    batch_id  uuid REFERENCES batch(id),
    quantity  numeric(18,3) NOT NULL CHECK (quantity > 0),
    unit_cost numeric(14,4) NOT NULL CHECK (unit_cost >= 0),
    ledger_id bigint REFERENCES stock_ledger(id)
);
CREATE INDEX ix_bill_supplier ON supplier_bill(supplier_id, status);
CREATE INDEX ix_po_status ON purchase_order(entity_id, status);
