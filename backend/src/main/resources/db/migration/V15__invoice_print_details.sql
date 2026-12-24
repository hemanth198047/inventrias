-- The HSN/SAC code printed on an invoice must be the one in force when the sale was made, not whatever the product says today.
ALTER TABLE sale_line ADD COLUMN hsn_sac text;
UPDATE sale_line l SET hsn_sac = p.hsn_sac
FROM product_variant v JOIN product p ON p.id = v.product_id
WHERE v.id = l.variant_id AND l.hsn_sac IS NULL;
-- Backfilled from the current product record for sales made before this column existed; those older values are best-effort.
