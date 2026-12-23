-- Phase 7: owner / buyer / executive insights and supplier ordering terms.
INSERT INTO permission(code, module, description) VALUES
 ('insights.owner',     'insights', 'Owner overview: sales, margin, cash, stock value'),
 ('insights.buyer',     'insights', 'Buyer views: cover, previous orders, minimum order checks'),
 ('insights.executive', 'insights', 'Executive views: location comparison, stock ageing, dead stock'),
 ('supplier.terms',     'insights', 'Set supplier minimum order value and lead time');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.module = 'insights' WHERE r.code IN ('OWNER','ADMIN');
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('insights.owner','insights.buyer','supplier.terms') WHERE r.code = 'MANAGER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('insights.buyer') WHERE r.code = 'PURCHASER';
INSERT INTO role_permission(role_id, permission_code)
SELECT r.id, p.code FROM role r JOIN permission p ON p.code IN ('insights.executive','insights.owner') WHERE r.code IN ('ACCOUNTANT','AUDITOR');

ALTER TABLE supplier ADD COLUMN min_order_value numeric(14,2) NOT NULL DEFAULT 0 CHECK (min_order_value >= 0),
                     ADD COLUMN lead_time_days integer CHECK (lead_time_days IS NULL OR lead_time_days BETWEEN 0 AND 365);
CREATE INDEX ix_sale_sold_at ON sale(entity_id, sold_at);
