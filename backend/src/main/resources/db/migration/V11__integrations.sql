-- Phase 8: integration connections (sandbox only), signed webhooks, channel orders, stock-push log.
INSERT INTO permission(code, module, description) VALUES
 ('integration.manage', 'integrations', 'Create and change integration connections'),
 ('integration.read',   'integrations', 'View integrations, channel orders and push logs'),
 ('channel.order.decide','integrations','Accept or reject orders from sales channels'),
 ('export.accounting',  'integrations', 'Download journal and GST register exports');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'integrations' WHERE r.code IN ('OWNER','ADMIN');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('integration.read','channel.order.decide') WHERE r.code = 'MANAGER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code = 'export.accounting' WHERE r.code IN ('ACCOUNTANT','AUDITOR');

CREATE TABLE integration_connection (
    id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id   uuid NOT NULL REFERENCES org_entity(id),
    code        text NOT NULL CHECK (code ~ '^[a-z0-9-]{2,30}$'),
    kind        text NOT NULL CHECK (kind IN ('MARKETPLACE','ECOMMERCE')),
    provider    text NOT NULL CHECK (length(btrim(provider)) > 0),
    -- Only sandbox exists. A live mode must be a deliberate migration that ships with a real, tested provider adapter.
    mode        text NOT NULL DEFAULT 'SANDBOX' CHECK (mode = 'SANDBOX'),
    location_id uuid NOT NULL,                       -- the stock location this channel sells from
    secret_env  text NOT NULL CHECK (secret_env ~ '^[A-Z][A-Z0-9_]{2,60}$'),  -- NAME of the environment variable holding the webhook secret; the secret itself is never stored
    is_active   boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (location_id, entity_id) REFERENCES location(id, entity_id),
    UNIQUE (entity_id, code), UNIQUE (id, entity_id)
);
CREATE TABLE webhook_event (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    connection_id uuid NOT NULL REFERENCES integration_connection(id),
    event_id      text NOT NULL CHECK (length(event_id) BETWEEN 1 AND 100),
    received_at   timestamptz NOT NULL DEFAULT now(),
    outcome       text NOT NULL CHECK (outcome IN ('ORDER_RECORDED','DUPLICATE_IGNORED','REJECTED')),
    detail        text,
    UNIQUE (connection_id, event_id)
);
CREATE TABLE channel_order (
    id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_id     uuid NOT NULL,
    connection_id uuid NOT NULL,
    external_id   text NOT NULL CHECK (length(external_id) BETWEEN 1 AND 100),
    status        text NOT NULL DEFAULT 'RECEIVED' CHECK (status IN ('RECEIVED','ACCEPTED','REJECTED','NEEDS_ATTENTION')),
    customer_name text,
    note          text,
    received_at   timestamptz NOT NULL DEFAULT now(),
    decided_by    uuid REFERENCES app_user(id),
    decided_at    timestamptz,
    FOREIGN KEY (connection_id, entity_id) REFERENCES integration_connection(id, entity_id),
    UNIQUE (connection_id, external_id)
);
CREATE TABLE channel_order_line (
    id             uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id       uuid NOT NULL REFERENCES channel_order(id),
    sku            text NOT NULL,
    quantity       numeric(18,3) NOT NULL CHECK (quantity > 0),
    unit_price     numeric(14,2),
    variant_id     uuid REFERENCES product_variant(id),   -- NULL when the SKU did not match anything in the catalogue
    reservation_id uuid REFERENCES stock_reservation(id)
);
CREATE TABLE stock_push_log (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    connection_id uuid NOT NULL REFERENCES integration_connection(id),
    variant_id    uuid NOT NULL REFERENCES product_variant(id),
    sku           text NOT NULL,
    quantity      numeric(18,3) NOT NULL,
    status        text NOT NULL CHECK (status = 'SANDBOX_RECORDED'),   -- nothing is ever pushed to a marketplace from this build
    created_at    timestamptz NOT NULL DEFAULT now()
);
