-- Split bills and table moves. An open order is identified by (table, split number): split 0 is the table's main order, higher numbers are separate bills
-- for the same table (for example guests paying separately). Orders created before this keep split 0.
ALTER TABLE kot ADD COLUMN split_no   integer NOT NULL DEFAULT 0 CHECK (split_no >= 0);
ALTER TABLE kot ADD COLUMN split_from uuid REFERENCES kot(id);
DROP INDEX ux_kot_one_open_per_table;
CREATE UNIQUE INDEX ux_kot_open_per_table_split ON kot(table_id, split_no) WHERE status = 'OPEN';
