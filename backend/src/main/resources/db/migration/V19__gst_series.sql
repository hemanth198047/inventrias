-- One invoice number series per GSTIN. The business's own (entity) GSTIN keeps the INV/CN series; every other GSTIN used by a location
-- gets a letter on first use (invoices IA/.., IB/..; credit notes XA/.., XB/..) so numbers stay consecutive per registration and within 16 characters.
CREATE TABLE gst_series (
    entity_id  uuid NOT NULL REFERENCES org_entity(id),
    gstin      text NOT NULL,
    letter     char(1) NOT NULL CHECK (letter ~ '^[A-Z]$'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (entity_id, gstin),
    UNIQUE (entity_id, letter)
);
