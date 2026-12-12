-- CS 166 - constraint tests
--   psql -X -d nflcap_dev -f tests/test_constraints.sql
-- bad rows must be rejected by the named constraint, valid ones must go through.
-- each test is rolled back.
--
-- fixtures (real rows the tests rely on; the block below the function stops the run if one is
-- missing or has changed):
--   contract 18849   Patrick Mahomes (player 00-0033873), active, KC, has a 2026 contract_year row
--   contract 1       an inactive contract with contract years and no dead money
--   player 00-0000003  a player with no active contract (gets signed in test 47)
--   scenario 92      a saved scenario with 5 moves
--   trade 2062       a trade between ATL and JAX (KC not involved)
--   app_user fan     an existing username
--   pick 2007        the 1986 #1 pick (TB), never signed, so no player on it
--   player JAC631960 Bo Jackson, already on his 1987 pick (2522)
--
-- the point is to show the constraints actually do their job. it's not enough that a bad row
-- gets rejected, it has to be rejected by the constraint we meant to test, otherwise the test
-- fails. that caught a real mistake once: our "bad conference" test was getting stopped by the
-- conference/division check instead of the conference check.

\set ON_ERROR_STOP on
SET client_min_messages = warning;
BEGIN;

CREATE TEMP TABLE test_case (
    n          integer PRIMARY KEY,
    rule       text NOT NULL,
    attempt    text NOT NULL,
    setup      text,
    stmt       text NOT NULL,
    check_sql  text,            -- must return true for valid ops
    exp_state  char(5) NOT NULL,
    exp_name   text             -- constraint, or table.column for NOT NULL
);

-- runs one test and rolls it back. returns the sqlstate ('00000' = accepted)
-- the inner BEGIN/EXCEPTION block is a savepoint, so whatever the test did gets undone and the
-- next test starts from the same data
CREATE FUNCTION pg_temp.run_test(p_setup text, p_stmt text, p_check text,
                                 OUT got_state text, OUT got_name text, OUT message text)
LANGUAGE plpgsql AS $$
DECLARE
    v_ok boolean := true;
    v_constraint text;
    v_table text;
    v_column text;
BEGIN
    BEGIN
        IF p_setup IS NOT NULL THEN EXECUTE p_setup; END IF;
        EXECUTE p_stmt;
        IF p_check IS NOT NULL THEN EXECUTE p_check INTO v_ok; END IF;
        -- it worked. raise our own error anyway so the changes get rolled back like the
        -- failures do. ZZ000/ZZ001 are just made-up codes for "worked" / "worked but check failed".
        -- ZZ001 is passed back as the state, so it can never match an expected state
        RAISE EXCEPTION USING ERRCODE = CASE WHEN v_ok THEN 'ZZ000' ELSE 'ZZ001' END;
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_constraint = CONSTRAINT_NAME,
                                v_table = TABLE_NAME, v_column = COLUMN_NAME;
        IF SQLSTATE = 'ZZ000' THEN
            got_state := '00000'; got_name := NULL; message := 'accepted, effect confirmed';
        ELSIF SQLSTATE = 'ZZ001' THEN
            got_state := 'ZZ001'; got_name := NULL; message := 'accepted, but the effect check FAILED';
        ELSE
            got_state := SQLSTATE;
            got_name := COALESCE(NULLIF(v_constraint, ''), NULLIF(v_table || '.' || v_column, '.'));
            message := SQLERRM;
        END IF;
    END;
END $$;

-- stop before running anything if a fixture the tests rely on is missing or has changed
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM contract WHERE contract_id = 18849 AND player_id = '00-0033873'
                   AND team_id = 'KC' AND is_active)
       OR NOT EXISTS (SELECT 1 FROM contract_year WHERE contract_id = 18849 AND season = 2026) THEN
        RAISE EXCEPTION 'fixture missing: contract 18849 (Mahomes, active, KC, with a 2026 row)';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM contract WHERE contract_id = 1 AND NOT is_active)
       OR NOT EXISTS (SELECT 1 FROM contract_year WHERE contract_id = 1)
       OR EXISTS (SELECT 1 FROM dead_money WHERE contract_id = 1) THEN
        RAISE EXCEPTION 'fixture missing: contract 1 (inactive, with contract years, no dead money)';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM player WHERE player_id = '00-0000003')
       OR EXISTS (SELECT 1 FROM contract WHERE player_id = '00-0000003' AND is_active) THEN
        RAISE EXCEPTION 'fixture missing: player 00-0000003 (exists, no active contract)';
    END IF;
    IF (SELECT count(*) FROM scenario_move WHERE scenario_id = 92) <> 5 THEN
        RAISE EXCEPTION 'fixture missing: scenario 92 (with 5 moves)';
    END IF;
    IF (SELECT string_agg(team_id, ',' ORDER BY team_id) FROM trade_team WHERE trade_id = 2062)
       IS DISTINCT FROM 'ATL,JAX' THEN
        RAISE EXCEPTION 'fixture missing: trade 2062 (between ATL and JAX)';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM app_user WHERE username = 'fan') THEN
        RAISE EXCEPTION 'fixture missing: app_user fan';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM draft_pick WHERE pick_id = 2007 AND player_id IS NULL)
       OR NOT EXISTS (SELECT 1 FROM draft_pick WHERE pick_id = 2522 AND player_id = 'JAC631960') THEN
        RAISE EXCEPTION 'fixture missing: picks 2007 (unsigned) and 2522 (Bo Jackson)';
    END IF;
END $$;

INSERT INTO test_case (n, rule, attempt, setup, stmt, check_sql, exp_state, exp_name) VALUES
-- PK / UNIQUE
(1,  'PRIMARY KEY team', 'add a second team ARI', NULL,
     $q$INSERT INTO team (team_id, full_name, nickname, division) VALUES ('ARI', 'Austin Armadillos', 'Armadillos', 'NFC West')$q$,
     NULL, '23505', 'team_pkey'),
(2,  'PRIMARY KEY contract_year', 'second 2026 row for Mahomes'' contract', NULL,
     $q$INSERT INTO contract_year (contract_id, season, team_id, base_salary, cap_number) VALUES (18849, 2026, 'KC', 1000000, 1000000)$q$,
     NULL, '23505', 'contract_year_pkey'),
(3,  'PRIMARY KEY roster_spot', 'list Mahomes twice on the 2026 KC roster', NULL,
     $q$INSERT INTO roster_spot (season, team_id, player_id) VALUES (2026, 'KC', '00-0033873')$q$,
     NULL, '23505', 'roster_spot_pkey'),
(4,  'UNIQUE app_user.username', 'reuse username fan', NULL,
     $q$INSERT INTO app_user (username, email, display_name, role, created_at) VALUES ('fan', 'other@example.com', 'Other', 'fan', now())$q$,
     NULL, '23505', 'app_user_username_key'),
(5,  'UNIQUE player.gsis_id', 'second player with gsis_id 00-0000003', NULL,
     $q$INSERT INTO player (player_id, gsis_id, full_name, id_source) VALUES ('PFR-TEST01', '00-0000003', 'Copy Player', 'pfr')$q$,
     NULL, '23505', 'player_gsis_id_key'),
(6,  'UNIQUE draft_pick (season, overall_pick)', 'second 2026 pick #1', NULL,
     $q$INSERT INTO draft_pick (pick_id, season, round, overall_pick, original_team_id, owner_team_id) VALUES (99999, 2026, 1, 1, 'ARI', 'ARI')$q$,
     NULL, '23505', 'draft_pick_season_overall_pick_key'),
(7,  'UNIQUE draft_pick.player_id', 'give Bo Jackson his unsigned 1986 pick too', NULL,
     $q$UPDATE draft_pick SET player_id = 'JAC631960' WHERE pick_id = 2007$q$,
     NULL, '23505', 'draft_pick_player_id_key'),
-- NOT NULL
(8,  'NOT NULL player.full_name', 'player with no name', NULL,
     $q$INSERT INTO player (player_id, id_source) VALUES ('PFR-TEST02', 'pfr')$q$,
     NULL, '23502', 'player.full_name'),
(9,  'NOT NULL contract.is_active', 'contract with is_active NULL', NULL,
     $q$INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, is_active) VALUES ('00-0000003', 'ARI', 2026, 1, 1, 1, 0, 'UFA', NULL)$q$,
     NULL, '23502', 'contract.is_active'),
-- foreign keys
(10, 'FOREIGN KEY contract -> team', 'contract with team XXX', NULL,
     $q$INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, is_active) VALUES ('00-0000003', 'XXX', 2026, 1, 1, 1, 0, 'UFA', false)$q$,
     NULL, '23503', 'contract_team_id_fkey'),
(11, 'FOREIGN KEY roster_spot -> player', 'roster spot for a player who does not exist', NULL,
     $q$INSERT INTO roster_spot (season, team_id, player_id) VALUES (2026, 'KC', 'NO-SUCH-PLAYER')$q$,
     NULL, '23503', 'roster_spot_player_id_fkey'),
(12, 'FOREIGN KEY contract_year -> season', 'contract year in season 2050 (not in season)', NULL,
     $q$INSERT INTO contract_year (contract_id, season, team_id, cap_number) VALUES (18849, 2050, 'KC', 1)$q$,
     NULL, '23503', 'contract_year_season_fkey'),
(13, 'FOREIGN KEY trade_asset -> trade_team (composite)', 'asset moving from KC in a trade KC is not part of', NULL,
     $q$INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id) VALUES (2062, 'KC', 'ATL', 'player', '00-0033873')$q$,
     NULL, '23503', 'trade_asset_trade_id_from_team_id_fkey'),
(14, 'FOREIGN KEY (NO ACTION) scenario_move -> contract', 'delete a contract a saved scenario uses', NULL,
     $q$DELETE FROM contract WHERE contract_id = (SELECT min(contract_id) FROM scenario_move)$q$,
     NULL, '23503', 'scenario_move_contract_id_fkey'),
(15, 'FOREIGN KEY (ON DELETE RESTRICT) dead_money -> contract', 'delete a contract that has dead money',
     $q$INSERT INTO dead_money (contract_id, season, team_id, amount, reason) VALUES (1, 2026, 'DEN', 500000, 'cut_pre_june1')$q$,
     $q$DELETE FROM contract WHERE contract_id = 1$q$,
     NULL, '23503', 'dead_money_contract_id_fkey'),
-- CHECK
(16, 'CHECK division.division', 'division AFC Central (not East/North/South/West)', NULL,
     $q$INSERT INTO division (division, conference) VALUES ('AFC Central', 'AFC')$q$,
     NULL, '23514', 'division_division_check'),
(17, 'CHECK ck_division_in_conference', 'move the AFC East into the NFC', NULL,
     $q$UPDATE division SET conference = 'NFC' WHERE division = 'AFC East'$q$,
     NULL, '23514', 'ck_division_in_conference'),
(18, 'CHECK team.primary_color', 'color #12345G is not hex', NULL,
     $q$UPDATE team SET primary_color = '#12345G' WHERE team_id = 'ARI'$q$,
     NULL, '23514', 'team_primary_color_check'),
(19, 'CHECK ck_team_alias_season_range', 'alias whose last season is before its first', NULL,
     $q$INSERT INTO team_alias (alias, first_season, last_season, team_id) VALUES ('TST', 2020, 2010, 'ARI')$q$,
     NULL, '23514', 'ck_team_alias_season_range'),
(20, 'CHECK ck_season_projected_has_cap', 'projected season with no cap', NULL,
     $q$INSERT INTO season (season, salary_cap, cap_is_projected) VALUES (2043, NULL, true)$q$,
     NULL, '23514', 'ck_season_projected_has_cap'),
(21, 'CHECK player.height_in', 'player 100 inches tall', NULL,
     $q$UPDATE player SET height_in = 100 WHERE player_id = '00-0033873'$q$,
     NULL, '23514', 'player_height_in_check'),
(22, 'CHECK ck_player_gsis_id_matches', 'gsis player whose player_id is not the gsis_id', NULL,
     $q$INSERT INTO player (player_id, gsis_id, full_name, id_source) VALUES ('00-9999999', '00-9999998', 'Mismatch', 'gsis')$q$,
     NULL, '23514', 'ck_player_gsis_id_matches'),
(23, 'CHECK contract.total_value >= 0', 'negative contract value', NULL,
     $q$UPDATE contract SET total_value = -1 WHERE contract_id = 18849$q$,
     NULL, '23514', 'contract_total_value_check'),
(24, 'CHECK contract.contract_type', 'contract type Bogus', NULL,
     $q$UPDATE contract SET contract_type = 'Bogus' WHERE contract_id = 18849$q$,
     NULL, '23514', 'contract_contract_type_check'),
(25, 'CHECK ck_contract_terms_known', 'real contract with no total value', NULL,
     $q$UPDATE contract SET total_value = NULL WHERE contract_id = 18849$q$,
     NULL, '23514', 'ck_contract_terms_known'),
(26, 'CHECK ck_contract_inferred_shape', 'inferred contract that has terms', NULL,
     $q$UPDATE contract SET is_inferred = true, is_active = false WHERE contract_id = 1$q$,
     NULL, '23514', 'ck_contract_inferred_shape'),
(27, 'CHECK ck_contract_synthetic_id_range', 'synthetic contract with a real-range id', NULL,
     $q$INSERT INTO contract (contract_id, player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, is_active, is_synthetic) VALUES (99999, '00-0000003', 'ARI', 2026, 1, 1, 1, 0, 'UFA', false, true)$q$,
     NULL, '23514', 'ck_contract_synthetic_id_range'),
(28, 'EXCLUDE one_active_contract', 'second active contract for Mahomes', NULL,
     $q$INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, is_active) VALUES ('00-0033873', 'DAL', 2026, 1, 1000000, 1000000, 0, 'UFA', true)$q$,
     NULL, '23P01', 'one_active_contract'),
(29, 'CHECK contract_year.cap_number >= 0', 'negative cap number', NULL,
     $q$UPDATE contract_year SET cap_number = -5 WHERE contract_id = 18849 AND season = 2026$q$,
     NULL, '23514', 'contract_year_cap_number_check'),
(30, 'CHECK scenario_move.move_type', 'scenario move of type extend (dropped since the proposal)', NULL,
     $q$INSERT INTO scenario_move (scenario_id, contract_id, move_type) VALUES (92, 18849, 'extend')$q$,
     NULL, '23514', 'scenario_move_move_type_check'),
(31, 'CHECK ck_contract_year_void_no_salary', 'void year that pays a base salary', NULL,
     $q$UPDATE contract_year SET is_void_year = true WHERE contract_id = 18849 AND season = 2026$q$,
     NULL, '23514', 'ck_contract_year_void_no_salary'),
(32, 'CHECK ck_player_otc_id_matches', 'otc player whose player_id is not OTC- plus its otc_id', NULL,
     $q$INSERT INTO player (player_id, otc_id, full_name, id_source) VALUES ('OTC-1', 999999999, 'Mismatch', 'otc')$q$,
     NULL, '23514', 'ck_player_otc_id_matches'),
(33, 'CHECK dead_money.amount > 0', 'dead money of $0', NULL,
     $q$INSERT INTO dead_money (contract_id, season, team_id, amount, reason) VALUES (18849, 2026, 'KC', 0, 'cut_pre_june1')$q$,
     NULL, '23514', 'dead_money_amount_check'),
(34, 'CHECK dead_money.reason', 'dead money with reason retired', NULL,
     $q$INSERT INTO dead_money (contract_id, season, team_id, amount, reason) VALUES (18849, 2026, 'KC', 100, 'retired')$q$,
     NULL, '23514', 'dead_money_reason_check'),
(35, 'CHECK ck_team_cap_report_effective_ge_active', 'effective spending below active spending', NULL,
     $q$UPDATE team_cap_report SET effective_active_spending = active_cap_spending - 1 WHERE team_id = 'KC' AND season = 2027$q$,
     NULL, '23514', 'ck_team_cap_report_effective_ge_active'),
(36, 'CHECK ck_draft_pick_real_shape', 'real pick with no overall pick number', NULL,
     $q$INSERT INTO draft_pick (pick_id, season, round, original_team_id, owner_team_id) VALUES (99999, 2026, 1, 'ARI', 'ARI')$q$,
     NULL, '23514', 'ck_draft_pick_real_shape'),
(37, 'CHECK ck_draft_pick_future_shape', 'future (synthetic) pick in round 9', NULL,
     $q$INSERT INTO draft_pick (pick_id, season, round, original_team_id, owner_team_id, est_cap_value, is_synthetic) VALUES (99999, 2027, 9, 'ARI', 'ARI', 1000000, true)$q$,
     NULL, '23514', 'ck_draft_pick_future_shape'),
(38, 'FOREIGN KEY team -> division', 'move ARI to the AFC Central (no such division)', NULL,
     $q$UPDATE team SET division = 'AFC Central' WHERE team_id = 'ARI'$q$,
     NULL, '23503', 'team_division_fkey'),
(39, 'CHECK trade_team.role', 'trade role loaning', NULL,
     $q$INSERT INTO trade_team (trade_id, team_id, role) VALUES (2062, 'KC', 'loaning')$q$,
     NULL, '23514', 'trade_team_role_check'),
(40, 'CHECK ck_trade_asset_distinct_teams', 'asset moving from ATL to ATL', NULL,
     $q$INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id) VALUES (2062, 'ATL', 'ATL', 'player', '00-0033873')$q$,
     NULL, '23514', 'ck_trade_asset_distinct_teams'),
(41, 'CHECK ck_trade_asset_player_shape', 'player asset that also has a pick round', NULL,
     $q$INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id, pick_round) VALUES (2062, 'ATL', 'JAX', 'player', '00-0033873', 1)$q$,
     NULL, '23514', 'ck_trade_asset_player_shape'),
(42, 'CHECK ck_trade_asset_pick_shape', 'pick asset that names a player', NULL,
     $q$INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id, pick_season, pick_round, is_conditional) VALUES (2062, 'ATL', 'JAX', 'pick', '00-0033873', 2027, 1, false)$q$,
     NULL, '23514', 'ck_trade_asset_pick_shape'),
(43, 'CHECK app_user.email', 'email with no @', NULL,
     $q$INSERT INTO app_user (username, email, display_name, role, created_at) VALUES ('new.user', 'not-an-email', 'New', 'fan', now())$q$,
     NULL, '23514', 'app_user_email_check'),
(44, 'CHECK app_user.role', 'role owner', NULL,
     $q$INSERT INTO app_user (username, email, display_name, role, created_at) VALUES ('new.user', 'new@example.com', 'New', 'owner', now())$q$,
     NULL, '23514', 'app_user_role_check'),
(45, 'CHECK ck_scenario_move_restructure_amount', 'restructure with no converted amount', NULL,
     $q$INSERT INTO scenario_move (scenario_id, contract_id, move_type, converted_amount) VALUES (92, 18849, 'restructure', NULL)$q$,
     NULL, '23514', 'ck_scenario_move_restructure_amount'),
(46, 'CHECK ck_scenario_move_restructure_amount', 'cut that also has a converted amount', NULL,
     $q$INSERT INTO scenario_move (scenario_id, contract_id, move_type, converted_amount) VALUES (92, 18849, 'cut_pre_june1', 5000000)$q$,
     NULL, '23514', 'ck_scenario_move_restructure_amount'),
-- valid operations: things the app will really do. these should go through, and the check
-- query makes sure they had the effect we expect (e.g. the cut really leaves dead money)
(47, 'valid signing + GENERATED contract_id', 'sign player 00-0000003 to ARI without giving an id (contract + contract_year + roster_spot)', NULL,
     $q$WITH c AS (INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy, guaranteed, contract_type, status, is_active)
                  VALUES ('00-0000003', 'ARI', 2026, 1, 1255000, 1255000, 0, 'UFA', 'Active', true) RETURNING contract_id),
            y AS (INSERT INTO contract_year (contract_id, season, team_id, base_salary, cap_number) SELECT contract_id, 2026, 'ARI', 1255000, 1255000 FROM c)
       INSERT INTO roster_spot (season, team_id, player_id, status) VALUES (2026, 'ARI', '00-0000003', 'ACT')$q$,
     $q$SELECT count(*) = 1 FROM contract c
         WHERE c.player_id = '00-0000003' AND c.is_active AND c.contract_id < 10000001
           AND c.contract_id > (SELECT max(contract_id) FROM contract WHERE NOT is_synthetic AND contract_id <> c.contract_id)$q$,
     '00000', NULL),
(48, 'valid cut (pre June 1) records dead money', 'cut Mahomes in 2026: dead money row, remaining years deleted, contract terminated', NULL,
     $q$WITH d AS (INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
                  SELECT 18849, 2026, 'KC', SUM(COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0)), 'cut_pre_june1'
                  FROM contract_year WHERE contract_id = 18849 AND season >= 2026),
            x AS (DELETE FROM contract_year WHERE contract_id = 18849 AND season >= 2026)
       UPDATE contract SET is_active = false, status = 'Terminated' WHERE contract_id = 18849$q$,
     $q$SELECT (SELECT count(*) FROM contract_year WHERE contract_id = 18849 AND season >= 2026) = 0
           AND (SELECT recorded_dead_money > 0 FROM v_team_cap WHERE team_id = 'KC' AND season = 2026)
           AND (SELECT count(*) FROM contract WHERE contract_id = 18849 AND NOT is_active) = 1$q$,
     '00000', NULL),
(49, 'ON DELETE CASCADE contract -> contract_year', 'delete inactive contract 1, its years go with it', NULL,
     $q$DELETE FROM contract WHERE contract_id = 1$q$,
     $q$SELECT NOT EXISTS (SELECT 1 FROM contract_year WHERE contract_id = 1)$q$,
     '00000', NULL),
(50, 'ON DELETE CASCADE scenario -> scenario_move', 'delete scenario 92, its 5 moves go with it', NULL,
     $q$DELETE FROM scenario WHERE scenario_id = 92$q$,
     $q$SELECT NOT EXISTS (SELECT 1 FROM scenario_move WHERE scenario_id = 92)$q$,
     '00000', NULL),
(51, 'ON DELETE CASCADE trade -> trade_team -> trade_asset', 'delete trade 2062, its teams and assets go with it', NULL,
     $q$DELETE FROM trade WHERE trade_id = 2062$q$,
     $q$SELECT NOT EXISTS (SELECT 1 FROM trade_team WHERE trade_id = 2062)
           AND NOT EXISTS (SELECT 1 FROM trade_asset WHERE trade_id = 2062)$q$,
     '00000', NULL),
(52, 'GENERATED identity app_user.user_id', 'insert a user without an id, gets one above the loaded ids', NULL,
     $q$INSERT INTO app_user (username, email, display_name, role, created_at) VALUES ('new.user', 'new@example.com', 'New User', 'fan', now())$q$,
     $q$SELECT user_id > (SELECT max(user_id) FROM app_user WHERE username <> 'new.user') FROM app_user WHERE username = 'new.user'$q$,
     '00000', NULL),
-- added in phase 2 along with id_source 'app'
(53, 'CHECK ck_player_app_id_matches', 'app player whose id is not APP- plus six digits', NULL,
     $q$INSERT INTO player (player_id, full_name, id_source) VALUES ('APP-1', 'Bad Id', 'app')$q$,
     NULL, '23514', 'ck_player_app_id_matches');

CREATE TEMP TABLE test_result AS
SELECT t.n AS "#", t.rule, t.attempt,
       CASE WHEN t.exp_state = '00000' THEN 'accepted'
            ELSE 'rejected ' || t.exp_state || ' ' || t.exp_name END AS expected,
       CASE WHEN r.got_state IN ('00000', 'ZZ001') THEN r.message
            ELSE 'rejected ' || r.got_state || ' ' || COALESCE(r.got_name, '?') END AS actual,
       CASE WHEN r.got_state = t.exp_state
             AND (t.exp_name IS NULL OR r.got_name = t.exp_name)
            THEN 'PASS' ELSE 'FAIL' END AS result,
       r.message AS error_message
FROM test_case t
CROSS JOIN LATERAL pg_temp.run_test(t.setup, t.stmt, t.check_sql) r;

SELECT "#", rule, attempt, expected, actual, result FROM test_result ORDER BY "#";

-- error text for failures
SELECT "#", error_message FROM test_result WHERE result = 'FAIL' ORDER BY "#";

SELECT count(*) FILTER (WHERE result = 'PASS') || ' of ' || count(*) || ' tests PASS' AS summary
FROM test_result;

ROLLBACK;

-- sequences don't roll back, so reset them. the inserts above used up a few ids even though
-- their rows are gone, and this leaves the database the tests ran on with no gaps
\o /dev/null
\ir ../sql/sync_identity.sql
\o
