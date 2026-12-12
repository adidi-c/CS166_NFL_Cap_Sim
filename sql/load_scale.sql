-- CS 166 - optional synthetic scale rows for the indexing analysis
-- run after load.sql:
--   psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/load_scale.sql
-- contract_id >= 10,000,001, is_synthetic = true, no contract_type or status.
-- remove with: DELETE FROM contract WHERE is_synthetic;  (their contract_year rows cascade)
--
-- this is ~267k fake rows so the phase 2 EXPLAIN ANALYZE comparisons have enough data to
-- actually show a difference. v_team_cap skips contracts with is_synthetic = true, so the real
-- cap numbers don't change whether you load this or not.

\set ON_ERROR_STOP on
SET client_min_messages = warning;
BEGIN;

\copy contract (contract_id, player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, status, is_active, is_inferred, is_synthetic) FROM 'data/synthetic/scale/contract.csv' WITH (FORMAT csv, HEADER MATCH)
\copy contract_year (contract_id, season, team_id, base_salary, prorated_bonus, roster_bonus, option_bonus, workout_bonus, per_game_roster_bonus, other_bonus, guaranteed_salary, cap_number, cash_paid, is_void_year) FROM 'data/synthetic/scale/contract_year.csv' WITH (FORMAT csv, HEADER MATCH)

COMMIT;

ANALYZE contract;
ANALYZE contract_year;
