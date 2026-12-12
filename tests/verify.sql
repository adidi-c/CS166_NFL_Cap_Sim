-- CS 166 - check the load
--   psql -X -d nflcap_dev -f tests/verify.sql
-- read only (rolled back at the end)
--
-- each check is just "what we expect" vs "what's actually in the db". the expected counts are
-- what the CSVs had when we built them, so if you change a CSV on purpose update the number here.

\set ON_ERROR_STOP on
SET client_min_messages = warning;
BEGIN;

-- OTC's published cap space, to compare with v_team_cap. this file isn't part of the real
-- load, we only pull it into a temp table here to check our view gives the same numbers
CREATE TEMP TABLE otc_cap_space (
    season smallint, team text, otc_base_salary_cap bigint, cap_space bigint,
    effective_cap_space bigint, players smallint, active_cap_spending bigint, dead_money bigint,
    retrieved date, source_note text
) ON COMMIT DROP;
\copy otc_cap_space FROM 'data/manual/otc_cap_space.csv' WITH (FORMAT csv, HEADER MATCH)

CREATE TEMP VIEW checks AS
-- row counts: did every file load all of its rows
SELECT * FROM (VALUES
  (1,  'row count', 'team',                      '32',     (SELECT count(*) FROM team)::text),
  (2,  'row count', 'team_alias',                '90',     (SELECT count(*) FROM team_alias)::text),
  (3,  'row count', 'season',                    '63',     (SELECT count(*) FROM season)::text),
  (4,  'row count', 'player',                    '30688',  (SELECT count(*) FROM player)::text),
  (5,  'row count', 'contract (real)',           '50594',  (SELECT count(*) FROM contract WHERE NOT is_synthetic)::text),
  (6,  'row count', 'contract (inferred)',       '955',    (SELECT count(*) FROM contract WHERE is_inferred)::text),
  (7,  'row count', 'contract_year (CSV rows)',  '43092',  (SELECT count(*) FROM contract_year cy JOIN contract c USING (contract_id)
                                                             WHERE NOT c.is_synthetic AND NOT cy.is_estimated)::text),
  (8,  'row count', 'contract_year (estimated)', '1335',   (SELECT count(*) FROM contract_year WHERE is_estimated)::text),
  (9,  'row count', 'dead_money',                '6',      (SELECT count(*) FROM dead_money)::text),
  (10, 'row count', 'team_cap_report',           '64',     (SELECT count(*) FROM team_cap_report)::text),
  (11, 'row count', 'roster_spot',               '36236',  (SELECT count(*) FROM roster_spot)::text),
  (12, 'row count', 'draft_pick (real)',         '12927',  (SELECT count(*) FROM draft_pick WHERE NOT is_synthetic)::text),
  (13, 'row count', 'draft_pick (synthetic)',    '672',    (SELECT count(*) FROM draft_pick WHERE is_synthetic)::text),
  (14, 'row count', 'trade',                     '1675',   (SELECT count(*) FROM trade)::text),
  (15, 'row count', 'trade_team',                '3356',   (SELECT count(*) FROM trade_team)::text),
  (16, 'row count', 'trade_asset',               '4975',   (SELECT count(*) FROM trade_asset)::text),
  (17, 'row count', 'app_user',                  '3',      (SELECT count(*) FROM app_user)::text),
  (18, 'row count', 'scenario',                  '10',     (SELECT count(*) FROM scenario)::text),
  (19, 'row count', 'scenario_move',             '31',     (SELECT count(*) FROM scenario_move)::text)
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- scale rows are optional, so 0 is fine, but a partial load isn't
SELECT * FROM (VALUES
  (20, 'scale rows', 'contract (synthetic)',      '0 or 66697',
       (SELECT count(*) FROM contract WHERE is_synthetic)::text),
  (21, 'scale rows', 'contract_year (synthetic)', '0 or 200000',
       (SELECT count(*) FROM contract_year cy JOIN contract c USING (contract_id) WHERE c.is_synthetic)::text)
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- estimated rows: right number per season, only on active real contracts (not inactive,
-- inferred or synthetic; no CHECK can see the contract's flags from contract_year), and with them in
-- our 2027 totals land close to OTC's (within $5M a team on average)
SELECT * FROM (VALUES
  (22, 'estimates', 'estimated rows 2026', '496', (SELECT count(*) FROM contract_year WHERE is_estimated AND season = 2026)::text),
  (23, 'estimates', 'estimated rows 2027', '307', (SELECT count(*) FROM contract_year WHERE is_estimated AND season = 2027)::text),
  (24, 'estimates', 'estimated rows 2028', '297', (SELECT count(*) FROM contract_year WHERE is_estimated AND season = 2028)::text),
  (25, 'estimates', 'estimated rows 2029', '235', (SELECT count(*) FROM contract_year WHERE is_estimated AND season = 2029)::text),
  (26, 'estimates', 'estimated rows on inactive, inferred or synthetic contracts', '0',
       (SELECT count(*) FROM contract_year cy JOIN contract c USING (contract_id)
        WHERE cy.is_estimated AND (NOT c.is_active OR c.is_inferred OR c.is_synthetic))::text),
  (27, 'estimates', '2027 live minus OTC active spending, avg per team, within $5M', 'yes',
       (SELECT CASE WHEN abs(avg(active_cap - reported_active_cap)) <= 5000000 THEN 'yes' ELSE 'no' END
               || ' ($' || round(avg(active_cap - reported_active_cap)) || ')'
        FROM v_team_cap WHERE season = 2027))
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- schema: the right number of each constraint type, and no extra indexes. secondary indexes
-- only come from sql/indexes.sql and are all named ix_..., so 36 and 37 leave those out. that
-- way adding or dropping one for the indexing analysis doesn't break this file
SELECT * FROM (VALUES
  (28, 'schema', 'tables',                             '17', (SELECT count(*) FROM pg_tables WHERE schemaname = 'public')::text),
  (29, 'schema', 'views',                              '2',  (SELECT count(*) FROM pg_views WHERE schemaname = 'public')::text),
  (30, 'schema', 'primary keys',                       '17', (SELECT count(*) FROM pg_constraint WHERE contype = 'p' AND connamespace = 'public'::regnamespace)::text),
  (31, 'schema', 'foreign keys',                       '33', (SELECT count(*) FROM pg_constraint WHERE contype = 'f' AND connamespace = 'public'::regnamespace)::text),
  (32, 'schema', 'unique constraints',                 '9',  (SELECT count(*) FROM pg_constraint WHERE contype = 'u' AND connamespace = 'public'::regnamespace)::text),
  (33, 'schema', 'check constraints',                  '60', (SELECT count(*) FROM pg_constraint WHERE contype = 'c' AND connamespace = 'public'::regnamespace)::text),
  (34, 'schema', 'exclusion constraints',              '1',  (SELECT count(*) FROM pg_constraint WHERE contype = 'x' AND connamespace = 'public'::regnamespace)::text),
  (35, 'schema', 'constraints not validated',          '0',  (SELECT count(*) FROM pg_constraint WHERE NOT convalidated AND connamespace = 'public'::regnamespace)::text),
  (36, 'schema', 'indexes (all back a PK/UNIQUE/EXCLUDE)', '27',
       (SELECT count(*) FROM pg_index i JOIN pg_class t ON t.oid = i.indrelid
        JOIN pg_class x ON x.oid = i.indexrelid
        WHERE t.relnamespace = 'public'::regnamespace AND x.relname NOT LIKE 'ix\_%')::text),
  (37, 'schema', 'secondary indexes not from indexes.sql', '0',
       (SELECT count(*) FROM pg_index i JOIN pg_class t ON t.oid = i.indrelid
        JOIN pg_class x ON x.oid = i.indexrelid
        WHERE t.relnamespace = 'public'::regnamespace AND x.relname NOT LIKE 'ix\_%'
          AND NOT EXISTS (SELECT 1 FROM pg_constraint c WHERE c.conindid = i.indexrelid))::text)
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- business rules we care about, checked against the real data
SELECT * FROM (VALUES
  (38, 'business rule', 'players with more than one active contract', '0',
       (SELECT count(*) FROM (SELECT player_id FROM contract WHERE is_active
                              GROUP BY player_id HAVING count(*) > 1) x)::text),
  (39, 'business rule', 'player-seasons with more than one real contract_year row', '0',
       (SELECT count(*) FROM (SELECT c.player_id, cy.season FROM contract_year cy
                              JOIN contract c USING (contract_id) WHERE NOT c.is_synthetic
                              GROUP BY 1, 2 HAVING count(*) > 1) x)::text),
  (40, 'business rule', 'teams without both a 2026 and a 2027 cap report', '0',
       (SELECT count(*) FROM team t
        WHERE (SELECT count(*) FROM team_cap_report r
               WHERE r.team_id = t.team_id AND r.season IN (2026, 2027)) <> 2)::text),
  (41, 'business rule', 'seasons with a salary cap: first-last (count)', '2011-2028 (18)',
       (SELECT min(season) || '-' || max(season) || ' (' || count(*) || ')'
        FROM season WHERE salary_cap IS NOT NULL)),
  (42, 'business rule', 'projected caps (2027 and 2028 only)', '2027,2028',
       (SELECT string_agg(season::text, ',' ORDER BY season) FROM season WHERE cap_is_projected)),
  (43, 'business rule', 'real trades with fewer than two teams', '0',
       (SELECT count(*) FROM trade t
        WHERE (SELECT count(*) FROM trade_team tt WHERE tt.trade_id = t.trade_id) < 2)::text),
  (44, 'business rule', 'scenario moves on inactive or synthetic contracts', '0',
       (SELECT count(*) FROM scenario_move m JOIN contract c USING (contract_id)
        WHERE NOT c.is_active OR c.is_synthetic)::text),
  (45, 'business rule', 'v_team_cap reported_cap_space = OTC published cap space (of 64)', '64',
       (SELECT count(*) FROM otc_cap_space o
        JOIN team t ON t.nickname = o.team
        JOIN v_team_cap v ON v.team_id = t.team_id AND v.season = o.season
        WHERE v.reported_cap_space = o.cap_space)::text),
  (46, 'business rule', 'v_team_cap effective_cap_space = OTC effective cap space (of 64)', '64',
       (SELECT count(*) FROM otc_cap_space o
        JOIN team t ON t.nickname = o.team
        JOIN v_team_cap v ON v.team_id = t.team_id AND v.season = o.season
        WHERE v.effective_cap_space = o.effective_cap_space)::text)
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- the next generated id should be one past the biggest id. a sequence's next value is
-- last_value once it has been used (is_called), or last_value itself right after setval(.., false)
SELECT * FROM (VALUES
  (47, 'identity', 'next app_user.user_id',      (SELECT (max(user_id) + 1)::text FROM app_user),
       (SELECT (last_value + is_called::int)::text FROM app_user_user_id_seq)),
  (48, 'identity', 'next scenario.scenario_id',  (SELECT (max(scenario_id) + 1)::text FROM scenario),
       (SELECT (last_value + is_called::int)::text FROM scenario_scenario_id_seq)),
  (49, 'identity', 'next trade.trade_id',        (SELECT (max(trade_id) + 1)::text FROM trade),
       (SELECT (last_value + is_called::int)::text FROM trade_trade_id_seq)),
  (50, 'identity', 'next trade_asset.asset_id',  (SELECT (max(asset_id) + 1)::text FROM trade_asset),
       (SELECT (last_value + is_called::int)::text FROM trade_asset_asset_id_seq)),
  (51, 'identity', 'next contract.contract_id (real ids only)',
       (SELECT (max(contract_id) + 1)::text FROM contract WHERE NOT is_synthetic),
       (SELECT (last_value + is_called::int)::text FROM contract_contract_id_seq))
) AS v(n, area, check_name, expected, actual)
UNION ALL
-- added after the first 51 (kept at the end so the earlier numbers don't move)
SELECT * FROM (VALUES
  (52, 'row count', 'division',                  '8',      (SELECT count(*) FROM division)::text)
) AS v(n, area, check_name, expected, actual);

-- pass/fail is decided once here. a few checks aren't exact matches ("0 or 66697",
-- "yes ($...)"), hence the extra cases
CREATE TEMP VIEW results AS
SELECT n, area, check_name, expected, actual,
       expected = actual
       OR (expected LIKE '0 or %' AND actual IN ('0', substr(expected, 6)))
       OR (expected = 'yes' AND actual LIKE 'yes%') AS ok
FROM checks;

SELECT n AS "#", area, check_name AS "check", expected, actual,
       CASE WHEN ok THEN 'OK' ELSE 'FAIL' END AS result
FROM results
ORDER BY n;

SELECT count(*) FILTER (WHERE ok) || ' of ' || count(*) || ' checks OK' AS summary
FROM results;

ROLLBACK;
