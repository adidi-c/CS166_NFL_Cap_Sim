-- Runs each indexing test case once with EXPLAIN (ANALYZE, BUFFERS). We run it on a database
-- with the scale rows loaded, three times without sql/indexes.sql and three times with it:
--
--   scripts/rebuild.sh nflcap_scale --scale --no-indexes
--   psql -X -d nflcap_scale -c 'ANALYZE'
--   psql -X -d nflcap_scale -v ON_ERROR_STOP=1 -f tests/explain.sql > before-1.txt
--
-- The values are typed in, so it runs without any -v settings. The queries are the ones in
-- queries/ and in the Players tab. Case B takes about two minutes without indexes.

\pset pager off
SET jit = off;   -- JIT compile time only adds noise to queries this size

\echo '=== A. Q4, one team (KC 2026) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT p.full_name     AS player,
       p.position,
       cy.cap_number   AS cap_hit,
       (SELECT ROUND(AVG(cy2.cap_number))::bigint
        FROM contract_year cy2
        JOIN contract c2 USING (contract_id)
        WHERE cy2.team_id = cy.team_id
          AND cy2.season  = cy.season
          AND NOT c2.is_synthetic) AS team_avg,
       cy.cap_number - (SELECT ROUND(AVG(cy2.cap_number))::bigint
                        FROM contract_year cy2
                        JOIN contract c2 USING (contract_id)
                        WHERE cy2.team_id = cy.team_id
                          AND cy2.season  = cy.season
                          AND NOT c2.is_synthetic) AS over_avg
FROM contract_year cy
JOIN contract c USING (contract_id)
JOIN player   p USING (player_id)
WHERE cy.team_id = 'KC'
  AND cy.season  = 2026
  AND NOT c.is_synthetic
  AND cy.cap_number > (SELECT AVG(cy2.cap_number)
                       FROM contract_year cy2
                       JOIN contract c2 USING (contract_id)
                       WHERE cy2.team_id = cy.team_id
                         AND cy2.season  = cy.season
                         AND NOT c2.is_synthetic)
ORDER BY cap_hit DESC;

\echo '=== B. Q4, every team (2026) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT count(*) FROM (
    SELECT p.full_name     AS player,
           p.position,
           cy.cap_number   AS cap_hit,
           (SELECT ROUND(AVG(cy2.cap_number))::bigint
            FROM contract_year cy2
            JOIN contract c2 USING (contract_id)
            WHERE cy2.team_id = cy.team_id
              AND cy2.season  = cy.season
              AND NOT c2.is_synthetic) AS team_avg,
           cy.cap_number - (SELECT ROUND(AVG(cy2.cap_number))::bigint
                            FROM contract_year cy2
                            JOIN contract c2 USING (contract_id)
                            WHERE cy2.team_id = cy.team_id
                              AND cy2.season  = cy.season
                              AND NOT c2.is_synthetic) AS over_avg
    FROM contract_year cy
    JOIN contract c USING (contract_id)
    JOIN player   p USING (player_id)
    WHERE cy.season  = 2026
      AND NOT c.is_synthetic
      AND cy.cap_number > (SELECT AVG(cy2.cap_number)
                           FROM contract_year cy2
                           JOIN contract c2 USING (contract_id)
                           WHERE cy2.team_id = cy.team_id
                             AND cy2.season  = cy.season
                             AND NOT c2.is_synthetic)
    ORDER BY cap_hit DESC
) x;

\echo '=== C. player name search, contains ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT player_id, full_name FROM player WHERE full_name ILIKE '%mahom%';

\echo '=== D. player name search, starts with ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT player_id, full_name FROM player WHERE lower(full_name) LIKE 'patrick ma%';

\echo '=== E. Q6, one team (KC 2026) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT p.full_name    AS player,
       p.position,
       r.status       AS roster_status,
       cy.cap_number  AS this_season_cap
FROM roster_spot r
JOIN player p USING (player_id)
LEFT JOIN (contract_year cy
           JOIN contract c ON c.contract_id = cy.contract_id)
       ON c.player_id = r.player_id
      AND cy.season   = r.season
      AND cy.team_id  = r.team_id
      AND NOT c.is_synthetic
WHERE r.season  = 2026
  AND r.team_id = 'KC'
  AND NOT EXISTS (SELECT 1
                  FROM contract_year cy2
                  JOIN contract c2 ON c2.contract_id = cy2.contract_id
                  WHERE c2.player_id = r.player_id
                    AND cy2.season   = 2026 + 1
                    AND NOT c2.is_synthetic)
ORDER BY this_season_cap DESC NULLS LAST, player;

\echo '=== F. Q6, every team (2026) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT count(*) FROM (
    SELECT p.full_name    AS player,
           p.position,
           r.status       AS roster_status,
           cy.cap_number  AS this_season_cap
    FROM roster_spot r
    JOIN player p USING (player_id)
    LEFT JOIN (contract_year cy
               JOIN contract c ON c.contract_id = cy.contract_id)
           ON c.player_id = r.player_id
          AND cy.season   = r.season
          AND cy.team_id  = r.team_id
          AND NOT c.is_synthetic
    WHERE r.season  = 2026
      AND NOT EXISTS (SELECT 1
                      FROM contract_year cy2
                      JOIN contract c2 ON c2.contract_id = cy2.contract_id
                      WHERE c2.player_id = r.player_id
                        AND cy2.season   = 2026 + 1
                        AND NOT c2.is_synthetic)
    ORDER BY this_season_cap DESC NULLS LAST, player
) x;

\echo '=== G. Q2, top 5 cap hits by position (2026) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT count(*) FROM (
    WITH ranked AS (
        SELECT p.position,
               RANK() OVER (PARTITION BY p.position ORDER BY cy.cap_number DESC) AS pos_rank,
               p.full_name,
               cy.team_id,
               cy.cap_number
        FROM contract_year cy
        JOIN contract c USING (contract_id)
        JOIN player   p USING (player_id)
        WHERE cy.season = 2026
          AND NOT c.is_synthetic
          AND p.position IS NOT NULL
    )
    SELECT position,
           pos_rank   AS rank,
           full_name  AS player,
           team_id    AS team,
           cap_number AS cap_hit
    FROM ranked
    WHERE pos_rank <= 5
    ORDER BY position, pos_rank, full_name
) x;
