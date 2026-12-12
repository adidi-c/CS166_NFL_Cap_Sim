
\pset pager off
SET jit = off;

\echo
\echo '=== Q4 for KC 2026, WITH ix_contract_year_team_season ==='
EXPLAIN (ANALYZE, COSTS OFF)
SELECT count(*)
FROM contract_year cy
JOIN contract c USING (contract_id)
WHERE cy.team_id = 'KC' AND cy.season = 2026 AND NOT c.is_synthetic
  AND cy.cap_number > (SELECT AVG(cy2.cap_number)
                       FROM contract_year cy2
                       JOIN contract c2 USING (contract_id)
                       WHERE cy2.team_id = cy.team_id
                         AND cy2.season  = cy.season
                         AND NOT c2.is_synthetic);

BEGIN;
DROP INDEX ix_contract_year_team_season;

\echo
\echo '=== Same query, index dropped (inside a transaction) ==='
EXPLAIN (ANALYZE, COSTS OFF)
SELECT count(*)
FROM contract_year cy
JOIN contract c USING (contract_id)
WHERE cy.team_id = 'KC' AND cy.season = 2026 AND NOT c.is_synthetic
  AND cy.cap_number > (SELECT AVG(cy2.cap_number)
                       FROM contract_year cy2
                       JOIN contract c2 USING (contract_id)
                       WHERE cy2.team_id = cy.team_id
                         AND cy2.season  = cy.season
                         AND NOT c2.is_synthetic);

ROLLBACK;

\echo
\echo '=== After ROLLBACK, the index is back ==='
SELECT indexname FROM pg_indexes WHERE indexname = 'ix_contract_year_team_season';
