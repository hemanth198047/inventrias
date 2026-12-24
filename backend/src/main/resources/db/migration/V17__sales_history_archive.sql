-- Invoices from the previous system, kept for look-up and year-on-year totals only. They are NOT sales of this system: no stock, journal, till,
-- tax register or return can refer to them.
CREATE TABLE historic_sale (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id      uuid NOT NULL REFERENCES org_entity(id),
    import_id      uuid NOT NULL,
    location_id    uuid,
    invoice_no     text NOT NULL CHECK (length(btrim(invoice_no)) > 0),
    sold_on        date NOT NULL,
    customer_name  text,
    customer_phone text,
    taxable        numeric(14,2),
    tax            numeric(14,2),
    total          numeric(14,2) NOT NULL CHECK (total >= 0),
    payment_method text,
    imported_by    uuid REFERENCES app_user(id),
    imported_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, invoice_no),
    CHECK (taxable IS NULL OR tax IS NULL OR total = taxable + tax)
);
CREATE INDEX ix_historic_sale_date ON historic_sale(entity_id, sold_on);
