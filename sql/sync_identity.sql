-- CS 166 - move the identity sequences past the loaded ids
-- run after loading the CSVs (safe to run again):
--   psql -v ON_ERROR_STOP=1 -d nflcap -f sql/sync_identity.sql
-- the CSV rows keep their own ids, so without this the first generated id would be 1 and
-- clash with an existing row. contract only counts real rows: synthetic scale ids
-- (>= 10,000,001) are above the sequence's MAXVALUE of 10,000,000.

SELECT setval(pg_get_serial_sequence('app_user', 'user_id'),
              COALESCE(MAX(user_id), 0) + 1, false) FROM app_user;
SELECT setval(pg_get_serial_sequence('scenario', 'scenario_id'),
              COALESCE(MAX(scenario_id), 0) + 1, false) FROM scenario;
SELECT setval(pg_get_serial_sequence('trade', 'trade_id'),
              COALESCE(MAX(trade_id), 0) + 1, false) FROM trade;
SELECT setval(pg_get_serial_sequence('trade_asset', 'asset_id'),
              COALESCE(MAX(asset_id), 0) + 1, false) FROM trade_asset;
SELECT setval(pg_get_serial_sequence('contract', 'contract_id'),
              COALESCE(MAX(contract_id), 0) + 1, false) FROM contract WHERE NOT is_synthetic;
