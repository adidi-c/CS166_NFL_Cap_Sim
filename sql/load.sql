-- CS 166 - load the CSVs in data/
-- run from the repo root after create_database.sql:
--   psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/load.sql
-- HEADER MATCH needs postgres 15+. data/manual/ isn't loaded.
--
-- we list the columns on every \copy and use HEADER MATCH so that if someone renames or
-- reorders a CSV column, the load just fails instead of quietly putting data in the wrong place.
-- it's all one transaction, so if any row breaks a constraint nothing gets loaded and you can
-- just fix the CSV and run it again.

\set ON_ERROR_STOP on
-- used by the estimated contract years at the bottom
\set current_season 2026
\set max_proration_years 5
SET client_min_messages = warning;
BEGIN;

-- reference tables first, since almost everything else points at team and season
\copy division (division, conference) FROM 'data/clean/division.csv' WITH (FORMAT csv, HEADER MATCH)
\copy team (team_id, full_name, nickname, division, primary_color, secondary_color, logo_url) FROM 'data/clean/team.csv' WITH (FORMAT csv, HEADER MATCH)
\copy team_alias (alias, first_season, last_season, team_id, note) FROM 'data/clean/team_alias.csv' WITH (FORMAT csv, HEADER MATCH)
\copy season (season, salary_cap, cap_is_projected) FROM 'data/clean/season.csv' WITH (FORMAT csv, HEADER MATCH)

-- players and contracts. contract_year has to come after contract because of its FK
\copy player (player_id, gsis_id, otc_id, pfr_id, full_name, position, birth_date, college, height_in, weight_lb, id_source) FROM 'data/clean/player.csv' WITH (FORMAT csv, HEADER MATCH)
\copy contract (contract_id, player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, status, is_active, is_inferred, is_synthetic) FROM 'data/clean/contract.csv' WITH (FORMAT csv, HEADER MATCH)
\copy contract_year (contract_id, season, team_id, base_salary, prorated_bonus, roster_bonus, option_bonus, workout_bonus, per_game_roster_bonus, other_bonus, guaranteed_salary, cap_number, cash_paid, is_void_year) FROM 'data/clean/contract_year.csv' WITH (FORMAT csv, HEADER MATCH)

-- OTC's published 2026/2027 team cap numbers, and who was on which roster each season
\copy team_cap_report (team_id, season, as_of, dead_money, active_cap_spending, cap_adjustments, effective_active_spending, players_under_contract, source) FROM 'data/clean/team_cap_report.csv' WITH (FORMAT csv, HEADER MATCH)
\copy roster_spot (season, team_id, player_id, jersey_number, position, status) FROM 'data/clean/roster_spot.csv' WITH (FORMAT csv, HEADER MATCH)

-- draft and trades (real picks, then made up 2027-2029 picks)
\copy draft_pick (pick_id, season, round, overall_pick, original_team_id, owner_team_id, player_id, est_cap_value, is_synthetic) FROM 'data/clean/draft_pick.csv' WITH (FORMAT csv, HEADER MATCH)
\copy draft_pick (pick_id, season, round, overall_pick, original_team_id, owner_team_id, player_id, est_cap_value, is_synthetic) FROM 'data/synthetic/draft_pick_future.csv' WITH (FORMAT csv, HEADER MATCH)
\copy trade (trade_id, trade_date) FROM 'data/clean/trade.csv' WITH (FORMAT csv, HEADER MATCH)
\copy trade_team (trade_id, team_id, role) FROM 'data/clean/trade_team.csv' WITH (FORMAT csv, HEADER MATCH)
\copy trade_asset (asset_id, trade_id, from_team_id, to_team_id, asset_type, player_id, draft_pick_id, pick_season, pick_round, pick_number, is_conditional) FROM 'data/clean/trade_asset.csv' WITH (FORMAT csv, HEADER MATCH)

-- app tables. all made up: 40 users and their saved what-if scenarios
\copy app_user (user_id, username, email, display_name, role, favorite_team_id, created_at) FROM 'data/synthetic/app_user.csv' WITH (FORMAT csv, HEADER MATCH)
\copy scenario (scenario_id, user_id, team_id, season, name, description, created_at) FROM 'data/synthetic/scenario.csv' WITH (FORMAT csv, HEADER MATCH)
\copy scenario_move (scenario_id, contract_id, move_type, converted_amount) FROM 'data/synthetic/scenario_move.csv' WITH (FORMAT csv, HEADER MATCH)

-- sample dead money: made up (the source has no dead money history), 6 rows for real cuts and
-- trades in 2024-2025, amounts estimated from the contracts' bonus proration. kept out of 2026-2027
-- so they don't add to OverTheCap's reported dead money there. the app adds real rows from now on
\copy dead_money (contract_id, season, team_id, amount, reason, recorded_at) FROM 'data/synthetic/dead_money.csv' WITH (FORMAT csv, HEADER MATCH)

-- estimated contract years (not in any CSV)
-- OTC has no season rows for some active contracts (mostly 2026 rookies), so fill in
-- :current_season to the last contract year where the player has no real row:
-- cap = apy, prorated = guaranteed / min(years, 5) for the first 5 years (signing bonuses
-- prorate over at most :max_proration_years seasons), base = the rest
--
-- without these, every team's 2027 spending came out about $18M lower than OTC's number.
-- it's a flat estimate (real rookie deals go up each year) but the yearly cap total is right.
-- if the player was on exactly one current-season roster we charge that team, otherwise the
-- team that signed him. round() matters here: integer division is off by a dollar on 175 rows.
INSERT INTO contract_year (contract_id, season, team_id, base_salary, prorated_bonus, cap_number,
                           is_estimated)
SELECT e.contract_id, e.season, e.team_id,
       e.apy - e.prorated_bonus, e.prorated_bonus, e.apy, true
FROM (
    SELECT c.contract_id, s.season, c.apy,
           COALESCE((SELECT CASE WHEN count(*) = 1 THEN min(r.team_id) END
                     FROM roster_spot r
                     WHERE r.player_id = c.player_id AND r.season = :current_season),
                    c.team_id) AS team_id,
           CASE WHEN s.season - c.year_signed < :max_proration_years
                THEN LEAST(round(c.guaranteed::numeric / LEAST(c.years, :max_proration_years)), c.apy)::bigint
                ELSE 0
           END AS prorated_bonus
    FROM contract c
    JOIN season s ON s.season BETWEEN :current_season AND c.year_signed + c.years - 1
    WHERE c.is_active AND NOT c.is_synthetic AND NOT c.is_inferred
      AND NOT EXISTS (SELECT 1
                      FROM contract_year cy
                      JOIN contract c2 ON c2.contract_id = cy.contract_id
                      WHERE c2.player_id = c.player_id
                        AND cy.season = s.season
                        AND NOT cy.is_estimated AND NOT c2.is_synthetic)
) e;

-- we loaded the CSV ids as-is, so bump the id sequences past them or the app's first insert
-- would try to reuse id 1. done before COMMIT so a load never ends up half synced
\ir sync_identity.sql

COMMIT;

ANALYZE;
