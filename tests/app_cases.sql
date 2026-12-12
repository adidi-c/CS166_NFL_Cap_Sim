-- SQL versions of the app's transaction tests.
-- Each case shows the data before, runs the same statements the app runs, shows the data after,
-- then rolls back so nothing sticks and shows the data once more. Run from the repo root on a
-- fresh build:
--   scripts/rebuild.sh nflcap_test
--   psql -X -d nflcap_test -f tests/app_cases.sql
--
-- fixtures:
--   player 00-0031544  Amari Cooper, no active contract
--   contract 18849     Patrick Mahomes, KC
--   contract 15383     Chris Jones (player 00-0032762), KC
--   contract 28367     Maxx Crosby (player 00-0034973), LV
\pset pager off
-- case 5 fails on purpose, and the script has to keep going after it
\set ON_ERROR_STOP off


-- ---------------------------------------------------------------------------------------------
\echo
\echo '=== case 1: sign Amari Cooper to KC, 3 years, $30M, $9M bonus, $15M guaranteed'

CREATE TEMP VIEW amari_state AS
SELECT (SELECT count(*) FROM contract WHERE player_id = '00-0031544' AND is_active) AS active_contracts,
       (SELECT string_agg(cy.season || ': ' || cy.base_salary || ' + ' || cy.prorated_bonus || ' = '
                          || cy.cap_number || ' (gtd ' || cy.guaranteed_salary || ')', ', ' ORDER BY cy.season)
        FROM contract_year cy JOIN contract c USING (contract_id)
        WHERE c.player_id = '00-0031544' AND c.is_active) AS new_years,
       (SELECT count(*) FROM roster_spot
        WHERE player_id = '00-0031544' AND season = 2026 AND team_id = 'KC') AS kc_2026_roster_spot,
       (SELECT cap_space FROM v_team_cap WHERE team_id = 'KC' AND season = 2026) AS kc_2026_space;

\echo '-- before'
SELECT * FROM amari_state;

BEGIN;
SELECT full_name FROM player WHERE player_id = '00-0031544' FOR UPDATE;

INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy, guaranteed,
                      contract_type, status, is_active)
VALUES ('00-0031544', 'KC', 2026, 3, 30000000, 10000000, 15000000, 'UFA', 'Active', true)
RETURNING contract_id AS cid \gset

INSERT INTO contract_year (contract_id, season, team_id, base_salary, prorated_bonus,
                           guaranteed_salary, cap_number)
VALUES (:cid, 2026, 'KC', 7000000, 3000000, 6000000, 10000000),
       (:cid, 2027, 'KC', 7000000, 3000000, 0, 10000000),
       (:cid, 2028, 'KC', 7000000, 3000000, 0, 10000000);

INSERT INTO roster_spot (season, team_id, player_id, position, status)
SELECT 2026, 'KC', player_id, position, 'ACT' FROM player WHERE player_id = '00-0031544'
ON CONFLICT DO NOTHING;

\echo '-- after'
SELECT * FROM amari_state;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM amari_state;


-- ---------------------------------------------------------------------------------------------
-- cases 2 and 3 look at the same things
CREATE TEMP VIEW mahomes_state AS
SELECT c.is_active,
       c.status,
       (SELECT count(*) FROM contract_year WHERE contract_id = c.contract_id AND season >= 2026) AS years_from_2026,
       (SELECT string_agg(season || ' ' || team_id || ' ' || amount || ' ' || reason, ', ' ORDER BY season)
        FROM dead_money WHERE contract_id = c.contract_id) AS dead_money,
       (SELECT cap_space FROM v_team_cap WHERE team_id = 'KC' AND season = 2026) AS kc_2026_space,
       (SELECT cap_space FROM v_team_cap WHERE team_id = 'KC' AND season = 2027) AS kc_2027_space
FROM contract c
WHERE c.contract_id = 18849;

\echo
\echo '=== case 2: cut Mahomes before June 1, 2026'
\echo '-- before'
SELECT * FROM mahomes_state;

BEGIN;
-- everything still owed: proration that hasn't counted yet plus guarantees (217,425,780)
SELECT SUM(COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0)) AS owed
FROM contract_year WHERE contract_id = 18849 AND season >= 2026;

INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
SELECT 18849, 2026, 'KC', SUM(COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0)), 'cut_pre_june1'
FROM contract_year WHERE contract_id = 18849 AND season >= 2026;

DELETE FROM contract_year WHERE contract_id = 18849 AND season >= 2026;

UPDATE contract SET is_active = false, status = 'Terminated' WHERE contract_id = 18849;

\echo '-- after'
SELECT * FROM mahomes_state;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM mahomes_state;


-- ---------------------------------------------------------------------------------------------
\echo
\echo '=== case 3: cut Mahomes after June 1, 2026'
\echo '-- before'
SELECT * FROM mahomes_state;

BEGIN;
-- this season keeps its own share (34,653,888) ...
INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
SELECT 18849, 2026, 'KC', COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0), 'cut_post_june1'
FROM contract_year WHERE contract_id = 18849 AND season = 2026;

-- ... and the rest moves to next season (182,771,892)
INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
SELECT 18849, 2027, 'KC', SUM(COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0)), 'cut_post_june1'
FROM contract_year WHERE contract_id = 18849 AND season >= 2027;

DELETE FROM contract_year WHERE contract_id = 18849 AND season >= 2026;

UPDATE contract SET is_active = false, status = 'June 1 Terminated' WHERE contract_id = 18849;

\echo '-- after'
SELECT * FROM mahomes_state;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM mahomes_state;


-- ---------------------------------------------------------------------------------------------
-- cases 4 and 5 look at the same things
CREATE TEMP VIEW jones_state AS
SELECT (SELECT string_agg(season || ' ' || team_id || ' bonus ' || prorated_bonus || ' cap ' || cap_number,
                          ', ' ORDER BY season)
        FROM contract_year WHERE contract_id = 15383 AND season BETWEEN 2026 AND 2028) AS jones_years,
       (SELECT string_agg(season || ' ' || team_id || ' ' || amount || ' ' || reason, ', ' ORDER BY season)
        FROM dead_money WHERE contract_id = 15383) AS dead_money,
       (SELECT max(trade_id) FROM trade) AS last_trade_id,
       (SELECT cap_space FROM v_team_cap WHERE team_id = 'KC' AND season = 2026) AS kc_2026_space,
       (SELECT cap_space FROM v_team_cap WHERE team_id = 'LV' AND season = 2026) AS lv_2026_space;

\echo
\echo '=== case 4: trade Chris Jones from KC to LV, 2026-11-30'
\echo '-- before'
SELECT * FROM jones_state;

BEGIN;
INSERT INTO trade (trade_date) VALUES ('2026-11-30') RETURNING trade_id AS tid \gset

INSERT INTO trade_team (trade_id, team_id, role)
VALUES (:tid, 'KC', 'giving'),
       (:tid, 'LV', 'receiving');

INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id)
VALUES (:tid, 'KC', 'LV', 'player', '00-0032762');

-- the bonus KC hasn't counted yet becomes KC's dead money (29,250,000)
INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
SELECT 15383, 2026, 'KC', SUM(COALESCE(prorated_bonus, 0)), 'trade'
FROM contract_year WHERE contract_id = 15383 AND season >= 2026;

-- his years move to LV without the bonus
UPDATE contract_year
SET team_id = 'LV',
    cap_number = GREATEST(cap_number - COALESCE(prorated_bonus, 0), 0),
    prorated_bonus = CASE WHEN prorated_bonus IS NULL THEN NULL ELSE 0 END
WHERE contract_id = 15383 AND season >= 2026;

INSERT INTO roster_spot (season, team_id, player_id, position, status)
SELECT 2026, 'LV', player_id, position, 'ACT' FROM player WHERE player_id = '00-0032762'
ON CONFLICT DO NOTHING;

\echo '-- after'
SELECT * FROM jones_state;
SELECT team_id, role FROM trade_team WHERE trade_id = :tid ORDER BY team_id;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM jones_state;


-- ---------------------------------------------------------------------------------------------
\echo
\echo '=== case 5: the same trade, then a second asset that breaks a rule'
\echo '-- before'
SELECT * FROM jones_state;

BEGIN;
INSERT INTO trade (trade_date) VALUES ('2026-11-30') RETURNING trade_id AS tid \gset

INSERT INTO trade_team (trade_id, team_id, role)
VALUES (:tid, 'KC', 'giving'),
       (:tid, 'LV', 'receiving');

INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id)
VALUES (:tid, 'KC', 'LV', 'player', '00-0032762');

INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
SELECT 15383, 2026, 'KC', SUM(COALESCE(prorated_bonus, 0)), 'trade'
FROM contract_year WHERE contract_id = 15383 AND season >= 2026;

UPDATE contract_year
SET team_id = 'LV',
    cap_number = GREATEST(cap_number - COALESCE(prorated_bonus, 0), 0),
    prorated_bonus = CASE WHEN prorated_bonus IS NULL THEN NULL ELSE 0 END
WHERE contract_id = 15383 AND season >= 2026;

\echo '-- after the first asset, still inside the transaction'
SELECT * FROM jones_state;

\echo '-- second asset: Crosby from LV to LV, which ck_trade_asset_distinct_teams does not allow'
INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id)
VALUES (:tid, 'LV', 'LV', 'player', '00-0034973');

\echo '-- and now nothing else in this transaction will run'
SELECT * FROM jones_state;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM jones_state;


-- ---------------------------------------------------------------------------------------------
\echo
\echo '=== case 6: restructure Mahomes in 2027, converting $20,000,000'

CREATE TEMP VIEW restructure_state AS
SELECT season, base_salary, prorated_bonus, guaranteed_salary, cap_number
FROM contract_year WHERE contract_id = 18849 AND season BETWEEN 2027 AND 2031;

\echo '-- before'
SELECT * FROM restructure_state ORDER BY season;

BEGIN;
-- the salary comes out of 2027 (and off the guarantee)
UPDATE contract_year
SET base_salary = base_salary - 20000000, cap_number = cap_number - 20000000,
    guaranteed_salary = CASE WHEN guaranteed_salary IS NULL THEN NULL
                             ELSE GREATEST(guaranteed_salary - 20000000, 0) END
WHERE contract_id = 18849 AND season = 2027;

-- and comes back as bonus, $4,000,000 a year over five years
UPDATE contract_year SET prorated_bonus = COALESCE(prorated_bonus, 0) + 4000000, cap_number = cap_number + 4000000
WHERE contract_id = 18849 AND season = 2027;
UPDATE contract_year SET prorated_bonus = COALESCE(prorated_bonus, 0) + 4000000, cap_number = cap_number + 4000000
WHERE contract_id = 18849 AND season = 2028;
UPDATE contract_year SET prorated_bonus = COALESCE(prorated_bonus, 0) + 4000000, cap_number = cap_number + 4000000
WHERE contract_id = 18849 AND season = 2029;
UPDATE contract_year SET prorated_bonus = COALESCE(prorated_bonus, 0) + 4000000, cap_number = cap_number + 4000000
WHERE contract_id = 18849 AND season = 2030;
UPDATE contract_year SET prorated_bonus = COALESCE(prorated_bonus, 0) + 4000000, cap_number = cap_number + 4000000
WHERE contract_id = 18849 AND season = 2031;

\echo '-- after'
SELECT * FROM restructure_state ORDER BY season;
ROLLBACK;

\echo '-- rolled back'
SELECT * FROM restructure_state ORDER BY season;


-- sequences don't roll back, so the trade and contract ids used above would leave gaps.
-- this puts them back for the next test
\o /dev/null
\ir ../sql/sync_identity.sql
\o
