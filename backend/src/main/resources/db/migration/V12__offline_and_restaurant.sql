-- Phase 9: offline POS sync exceptions, and restaurant (table / KOT) data. The restaurant API only exists when retail.features.restaurant=true.
INSERT INTO permission(code, module, description) VALUES
 ('offline.resolve', 'sales',      'Review and resolve offline sales that could not be synced'),
 ('kot.use',         'restaurant', 'Take table orders and send them to the kitchen'),
 ('kot.kitchen',     'restaurant', 'Update kitchen item status'),
 ('kot.void',        'restaurant', 'Void kitchen items already being prepared'),
 ('kot.manage',      'restaurant', 'Maintain dining tables');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('offline.resolve') OR p.module = 'restaurant' WHERE r.code IN ('OWNER','ADMIN','MANAGER');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('kot.use') WHERE r.code = 'CASHIER';

CREATE TABLE offline_sale_exception (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id      uuid NOT NULL REFERENCES org_entity(id),
    client_sale_id text NOT NULL CHECK (length(client_sale_id) BETWEEN 8 AND 80),
    location_id    uuid,
    payload        text NOT NULL,                     -- exactly what the device sent, so nothing a customer paid for is lost
    reason         text NOT NULL,
    status         text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','RESOLVED')),
    resolution     text,
    created_by     uuid REFERENCES app_user(id),
    created_at     timestamptz NOT NULL DEFAULT now(),
    resolved_by    uuid REFERENCES app_user(id),
    resolved_at    timestamptz,
    UNIQUE (entity_id, client_sale_id),
    CHECK (status = 'OPEN' OR (resolution IS NOT NULL AND resolved_at IS NOT NULL))
);

CREATE TABLE dining_table (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    code        text NOT NULL CHECK (code ~ '^[A-Za-z0-9_-]{1,12}$'),
    seats       integer NOT NULL DEFAULT 2 CHECK (seats BETWEEN 1 AND 50),
    is_active   boolean NOT NULL DEFAULT true,
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (location_id, code), UNIQUE (id, entity_id)
);
CREATE TABLE kot (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL,
    location_id uuid NOT NULL,
    table_id    uuid NOT NULL REFERENCES dining_table(id),
    number      text NOT NULL,
    status      text NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','BILLED','CANCELLED')),
    sale_id     uuid REFERENCES sale(id),
    created_by  uuid REFERENCES app_user(id),
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, number),
    CHECK ((status = 'BILLED') = (sale_id IS NOT NULL))
);
CREATE UNIQUE INDEX ux_kot_one_open_per_table ON kot(table_id) WHERE status = 'OPEN';
CREATE TABLE kot_line (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    kot_id      uuid NOT NULL REFERENCES kot(id),
    variant_id  uuid NOT NULL REFERENCES product_variant(id),
    quantity    numeric(18,3) NOT NULL CHECK (quantity > 0),
    note        text NOT NULL DEFAULT '',
    status      text NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW','PREPARING','READY','SERVED','VOID')),
    void_reason text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    CHECK (status <> 'VOID' OR void_reason IS NOT NULL)
);
