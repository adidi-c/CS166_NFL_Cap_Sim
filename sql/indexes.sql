-- Secondary indexes for the Phase 2 performance analysis.
-- Naming: ix_<table>_<columns> (verify.sql leaves anything starting with ix_ out of its index
-- counts). scripts/rebuild.sh runs this after load.sql unless you pass --no-indexes.

-- For Q4. Its correlated subquery asks for one team's contract years in one season, once for
-- every outer row, and without this each of those reads all of contract_year. The Cap Sheet tab
-- and Q1 filter on the same two columns. The primary key starts with contract_id, so it's no
-- help for a lookup by team.
CREATE INDEX IF NOT EXISTS ix_contract_year_team_season ON contract_year (team_id, season);

-- For the name box on the Players tab, which searches with ILIKE '%text%'. A normal B-tree
-- can't help when the pattern starts with %, but a trigram index can. pg_trgm comes with
-- Postgres and the database owner is allowed to turn it on.
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX IF NOT EXISTS ix_player_full_name_trgm ON player USING gin (full_name gin_trgm_ops);

-- For looking up all of one player's contracts: Q6's NOT EXISTS, the contract history on the
-- Players tab and the counts shown when a delete is refused. The only other index on player_id
-- is one_active_contract, which covers active contracts only.
CREATE INDEX IF NOT EXISTS ix_contract_player ON contract (player_id);
