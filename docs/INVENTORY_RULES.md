# Inventory rules
1. Stock changes only by posting to `stock_ledger`; `stock_balance` is derived and reconciled by `v_stock_reconciliation`.
2. Never negative: a post that would go below zero fails.
3. Corrections are reversals (new rows), never edits or deletes.
4. Each post may carry an idempotency key; repeating it returns the original result.
5. Cost: FIFO layers and weighted average are both kept; valuation shows both.
6. Reservations reduce *available*, not *on hand*.
7. Counts: counters see no system quantity; the adjustment = counted − (snapshot quantity + movements since the snapshot); approval posts it.
8. Transfers: send posts out and in-transit value; receive posts in; a shortfall needs a reason and goes to stock losses.
9. Repack: wastage above `retail.stock.repack-wastage-tolerance-pct` (default 2) is refused; cost is split by weight.
10. Serial items are tracked per unit; IMEIs must pass the Luhn check.
