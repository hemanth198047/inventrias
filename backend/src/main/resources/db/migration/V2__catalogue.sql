-- V2: catalogue - units, versioned tax rules, brands, categories, attributes, products, variants, barcodes.

CREATE TABLE unit_of_measure (
    code           text PRIMARY KEY CHECK (code ~ '^[A-Z]{1,10}$'),
    name           text     NOT NULL,
    dimension      text     NOT NULL CHECK (dimension IN ('COUNT','WEIGHT','VOLUME','LENGTH')),
    quantity_scale smallint NOT NULL CHECK (quantity_scale BETWEEN 0 AND 6),
    is_active      boolean  NOT NULL DEFAULT true
);
INSERT INTO unit_of_measure(code, name, dimension, quantity_scale) VALUES
 ('PCS','Piece','COUNT',0), ('PAIR','Pair','COUNT',0), ('SET','Set','COUNT',0),
 ('BOX','Box','COUNT',0), ('PACK','Pack','COUNT',0), ('DOZ','Dozen','COUNT',0),
 ('KG','Kilogram','WEIGHT',3), ('G','Gram','WEIGHT',0),
 ('L','Litre','VOLUME',3), ('ML','Millilitre','VOLUME',0),
 ('M','Metre','LENGTH',2);

CREATE TABLE uom_conversion (
    from_uom text NOT NULL REFERENCES unit_of_measure(code),
    to_uom   text NOT NULL REFERENCES unit_of_measure(code),
    factor   numeric(20,8) NOT NULL CHECK (factor > 0),
    PRIMARY KEY (from_uom, to_uom),
    CHECK (from_uom <> to_uom)
);
CREATE FUNCTION uom_conversion_same_dimension() RETURNS trigger AS $$
BEGIN
    IF (SELECT dimension FROM unit_of_measure WHERE code = NEW.from_uom)
       IS DISTINCT FROM (SELECT dimension FROM unit_of_measure WHERE code = NEW.to_uom) THEN
        RAISE EXCEPTION 'cannot convert between different dimensions (% -> %)', NEW.from_uom, NEW.to_uom
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_uom_conversion_dim BEFORE INSERT OR UPDATE ON uom_conversion
    FOR EACH ROW EXECUTE FUNCTION uom_conversion_same_dimension();
INSERT INTO uom_conversion(from_uom, to_uom, factor) VALUES
 ('KG','G',1000), ('G','KG',0.001), ('L','ML',1000), ('ML','L',0.001), ('DOZ','PCS',12), ('PCS','DOZ',0.08333333);

CREATE TABLE tax_class (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code        citext NOT NULL UNIQUE CHECK (code ~ '^[A-Za-z0-9_-]{1,30}$'),
    name        text   NOT NULL,
    description text   NOT NULL DEFAULT ''
);
CREATE TABLE tax_rule (
    id               uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    tax_class_id     uuid    NOT NULL REFERENCES tax_class(id),
    gst_rate_pct     numeric(6,3) NOT NULL CHECK (gst_rate_pct BETWEEN 0 AND 100),
    cess_rate_pct    numeric(6,3) NOT NULL DEFAULT 0 CHECK (cess_rate_pct BETWEEN 0 AND 100),
    valid_from       date    NOT NULL,
    valid_to         date,
    source_reference text    NOT NULL CHECK (length(btrim(source_reference)) > 0),
    source_url       text,
    verified_by      text,
    verified_on      date,
    notes            text    NOT NULL DEFAULT '',
    created_at       timestamptz NOT NULL DEFAULT now(),
    CHECK (valid_to IS NULL OR valid_to >= valid_from),
    EXCLUDE USING gist (tax_class_id WITH =, daterange(valid_from, valid_to, '[]') WITH &&)
);

CREATE TABLE brand (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id uuid    NOT NULL REFERENCES org_entity(id),
    name      citext  NOT NULL CHECK (length(btrim(name::text)) > 0),
    is_active boolean NOT NULL DEFAULT true,
    UNIQUE (entity_id, name),
    UNIQUE (id, entity_id)
);

CREATE TABLE category (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id uuid    NOT NULL REFERENCES org_entity(id),
    parent_id uuid    REFERENCES category(id),
    name      citext  NOT NULL CHECK (length(btrim(name::text)) > 0),
    is_active boolean NOT NULL DEFAULT true,
    CHECK (parent_id IS NULL OR parent_id <> id),
    UNIQUE NULLS NOT DISTINCT (entity_id, parent_id, name),
    UNIQUE (id, entity_id)
);
CREATE FUNCTION category_no_cycle() RETURNS trigger AS $$
BEGIN
    IF NEW.parent_id IS NOT NULL THEN
        IF (SELECT entity_id FROM category WHERE id = NEW.parent_id) IS DISTINCT FROM NEW.entity_id THEN
            RAISE EXCEPTION 'parent category belongs to a different entity' USING ERRCODE = 'check_violation';
        END IF;
        IF TG_OP = 'UPDATE' AND EXISTS (
            WITH RECURSIVE up(id, parent_id) AS (
                SELECT id, parent_id FROM category WHERE id = NEW.parent_id
                UNION ALL
                SELECT c.id, c.parent_id FROM category c JOIN up ON c.id = up.parent_id
            ) SELECT 1 FROM up WHERE id = NEW.id) THEN
            RAISE EXCEPTION 'category hierarchy would contain a cycle' USING ERRCODE = 'check_violation';
        END IF;
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_category_no_cycle BEFORE INSERT OR UPDATE OF parent_id ON category
    FOR EACH ROW EXECUTE FUNCTION category_no_cycle();

CREATE TABLE attribute_def (
    id        uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id uuid   NOT NULL REFERENCES org_entity(id),
    code      citext NOT NULL CHECK (code ~ '^[A-Za-z0-9_-]{1,30}$'),
    name      text   NOT NULL,
    UNIQUE (entity_id, code)
);
CREATE TABLE attribute_option (
    id           uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    attribute_id uuid   NOT NULL REFERENCES attribute_def(id) ON DELETE CASCADE,
    value        citext NOT NULL CHECK (length(btrim(value::text)) > 0),
    sort_order   integer NOT NULL DEFAULT 0,
    UNIQUE (attribute_id, value)
);

CREATE TABLE product (
    id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id       uuid    NOT NULL REFERENCES org_entity(id),
    name            text    NOT NULL CHECK (length(btrim(name)) > 0),
    description     text    NOT NULL DEFAULT '',
    category_id     uuid,
    brand_id        uuid,
    item_type       text    NOT NULL DEFAULT 'STOCKED' CHECK (item_type IN ('STOCKED','NON_STOCKED','SERVICE','CONSUMABLE','DIGITAL')),
    tracking_mode   text    NOT NULL DEFAULT 'NONE' CHECK (tracking_mode IN ('NONE','BATCH','SERIAL')),
    expiry_tracked  boolean NOT NULL DEFAULT false,
    base_uom        text    NOT NULL DEFAULT 'PCS' REFERENCES unit_of_measure(code),
    hsn_sac         text    CHECK (hsn_sac IS NULL OR hsn_sac ~ '^[0-9]{4,8}$'),
    tax_class_id    uuid    REFERENCES tax_class(id),
    lifecycle_state text    NOT NULL DEFAULT 'DRAFT' CHECK (lifecycle_state IN ('DRAFT','ACTIVE','DISCONTINUED','ARCHIVED')),
    ownership_model text    NOT NULL DEFAULT 'OWNED' CHECK (ownership_model IN ('OWNED','CONSIGNMENT')),
    warranty_months smallint CHECK (warranty_months IS NULL OR warranty_months BETWEEN 0 AND 600),
    has_variants    boolean NOT NULL DEFAULT false,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    version         integer NOT NULL DEFAULT 0,
    FOREIGN KEY (category_id, entity_id) REFERENCES category(id, entity_id),
    FOREIGN KEY (brand_id, entity_id)    REFERENCES brand(id, entity_id),
    UNIQUE (id, entity_id),
    CONSTRAINT ck_tracking_needs_stock CHECK (item_type IN ('STOCKED','CONSUMABLE') OR (tracking_mode = 'NONE' AND NOT expiry_tracked)),
    CONSTRAINT ck_expiry_needs_batch CHECK (NOT expiry_tracked OR tracking_mode = 'BATCH')
);
CREATE INDEX ix_product_entity_state ON product(entity_id, lifecycle_state);
CREATE INDEX ix_product_entity_lower_name ON product(entity_id, lower(name));
CREATE TRIGGER trg_product_touch BEFORE UPDATE ON product FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE FUNCTION product_lifecycle_guard() RETURNS trigger AS $$
BEGIN
    IF NEW.lifecycle_state = OLD.lifecycle_state THEN RETURN NEW; END IF;
    IF NOT ( (OLD.lifecycle_state = 'DRAFT'        AND NEW.lifecycle_state IN ('ACTIVE','ARCHIVED'))
          OR (OLD.lifecycle_state = 'ACTIVE'       AND NEW.lifecycle_state = 'DISCONTINUED')
          OR (OLD.lifecycle_state = 'DISCONTINUED' AND NEW.lifecycle_state IN ('ACTIVE','ARCHIVED')) ) THEN
        RAISE EXCEPTION 'illegal product lifecycle transition % -> %', OLD.lifecycle_state, NEW.lifecycle_state
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END $$ LANGUAGE plpgsql;
CREATE TRIGGER trg_product_lifecycle BEFORE UPDATE OF lifecycle_state ON product
    FOR EACH ROW EXECUTE FUNCTION product_lifecycle_guard();

CREATE TABLE product_uom (
    product_id     uuid NOT NULL REFERENCES product(id) ON DELETE CASCADE,
    uom_code       text NOT NULL REFERENCES unit_of_measure(code),
    factor_to_base numeric(20,8) NOT NULL CHECK (factor_to_base > 0),
    is_purchase    boolean NOT NULL DEFAULT false,
    is_sales       boolean NOT NULL DEFAULT false,
    PRIMARY KEY (product_id, uom_code)
);

CREATE TABLE product_axis (
    product_id   uuid NOT NULL REFERENCES product(id) ON DELETE CASCADE,
    attribute_id uuid NOT NULL REFERENCES attribute_def(id),
    position     smallint NOT NULL DEFAULT 0,
    PRIMARY KEY (product_id, attribute_id)
);

CREATE TABLE product_variant (
    id                     uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id              uuid   NOT NULL,
    product_id             uuid   NOT NULL,
    sku                    citext NOT NULL CHECK (sku ~ '^[A-Za-z0-9._/-]{1,40}$'),
    variant_name           text   NOT NULL DEFAULT '',
    standard_mrp           numeric(14,2) CHECK (standard_mrp IS NULL OR standard_mrp >= 0),
    standard_cost          numeric(14,4) CHECK (standard_cost IS NULL OR standard_cost >= 0),
    standard_selling_price numeric(14,2) CHECK (standard_selling_price IS NULL OR standard_selling_price >= 0),
    is_default             boolean NOT NULL DEFAULT false,
    is_active              boolean NOT NULL DEFAULT true,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    version                integer NOT NULL DEFAULT 0,
    FOREIGN KEY (product_id, entity_id) REFERENCES product(id, entity_id) ON DELETE CASCADE,
    UNIQUE (entity_id, sku),
    UNIQUE (id, entity_id)
);
CREATE UNIQUE INDEX ux_variant_one_default ON product_variant(product_id) WHERE is_default;
CREATE INDEX ix_variant_product ON product_variant(product_id);
CREATE TRIGGER trg_variant_touch BEFORE UPDATE ON product_variant FOR EACH ROW EXECUTE FUNCTION touch_updated_at();

CREATE TABLE variant_attribute (
    variant_id   uuid NOT NULL REFERENCES product_variant(id) ON DELETE CASCADE,
    attribute_id uuid NOT NULL REFERENCES attribute_def(id),
    option_id    uuid NOT NULL REFERENCES attribute_option(id),
    PRIMARY KEY (variant_id, attribute_id)
);

CREATE SEQUENCE internal_barcode_seq AS bigint MINVALUE 1 MAXVALUE 99999999999 NO CYCLE;

CREATE TABLE barcode (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid NOT NULL,
    variant_id    uuid NOT NULL,
    code          text NOT NULL CHECK (code ~ '^[\x21-\x7E]{1,48}$'),
    symbology     text NOT NULL CHECK (symbology IN ('EAN13','EAN8','UPCA','GTIN14','CODE128','QR','OTHER')),
    origin        text NOT NULL CHECK (origin IN ('INTERNAL_GENERATED','EXTERNAL_MANUFACTURER','SUPPLIER_ASSIGNED')),
    pack_quantity numeric(14,3) NOT NULL DEFAULT 1 CHECK (pack_quantity > 0),
    is_primary    boolean NOT NULL DEFAULT false,
    created_at    timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (variant_id, entity_id) REFERENCES product_variant(id, entity_id) ON DELETE CASCADE,
    UNIQUE (entity_id, code),
    CONSTRAINT ck_internal_barcode_shape CHECK (origin <> 'INTERNAL_GENERATED' OR (symbology = 'EAN13' AND code ~ '^2[0-9]{12}$')),
    CONSTRAINT ck_external_ean13_shape  CHECK (symbology <> 'EAN13' OR code ~ '^[0-9]{13}$'),
    CONSTRAINT ck_external_ean8_shape   CHECK (symbology <> 'EAN8'  OR code ~ '^[0-9]{8}$'),
    CONSTRAINT ck_external_upca_shape   CHECK (symbology <> 'UPCA'  OR code ~ '^[0-9]{12}$')
);
CREATE UNIQUE INDEX ux_barcode_one_primary ON barcode(variant_id) WHERE is_primary;
CREATE INDEX ix_barcode_variant ON barcode(variant_id);
