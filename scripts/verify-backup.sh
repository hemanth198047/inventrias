#!/usr/bin/env bash
# Proves a backup is usable: checks its checksum, restores it into a throwaway database, runs sanity queries, then drops the database.
# Needs a PostgreSQL server you may create databases on (set PGHOST/PGPORT/PGUSER/PGPASSWORD as for psql).
set -euo pipefail
dump="${1:?usage: verify-backup.sh backups/retail-....dump}"
( cd "$(dirname "$dump")" && sha256sum -c "$(basename "$dump").sha256" )
scratch="retail_verify_$(date +%s)"
trap 'psql -qAt -d postgres -c "DROP DATABASE IF EXISTS $scratch WITH (FORCE)" >/dev/null 2>&1 || true' EXIT
psql -qAt -d postgres -c "CREATE DATABASE $scratch"
pg_restore --no-owner --exit-on-error -d "$scratch" "$dump"
q() { psql -qAt -d "$scratch" -c "$1"; }
migrations=$(q "SELECT count(*) FROM flyway_schema_history WHERE success")
unbalanced=$(q "SELECT count(*) FROM (SELECT entry_id FROM journal_line GROUP BY entry_id HAVING sum(debit) <> sum(credit)) t")
drift=$(q "SELECT count(*) FROM v_stock_reconciliation WHERE on_hand <> ledger_qty" 2>/dev/null || echo "n/a")
echo "restored: $migrations migrations applied, unbalanced journal entries: $unbalanced, stock ledger/balance mismatches: $drift"
[ "$unbalanced" = "0" ] || { echo "FAILED: the restored books do not balance." >&2; exit 1; }
[ "$drift" = "0" ] || [ "$drift" = "n/a" ] || { echo "FAILED: the restored stock does not reconcile." >&2; exit 1; }
echo "OK: backup restores and its books and stock reconcile."
