-- title: Biggest cap hits by position
-- question: Who are the biggest cap hits at each position in a season?
-- features: window function RANK() OVER (PARTITION BY position ORDER BY cap_number DESC)
-- param: season int 2026
-- param: top_n int 5
-- rank every player within his own position first. A window function can't go in the
-- WHERE of the same query, so the ranking happens in the CTE and the outer query filters
-- on it. RANK instead of ROW_NUMBER so two players tied at the cutoff both make the list
WITH ranked AS (
    SELECT p.position,
           RANK() OVER (PARTITION BY p.position ORDER BY cy.cap_number DESC) AS pos_rank,
           p.full_name,
           cy.team_id,
           cy.cap_number
    FROM contract_year cy
    JOIN contract c USING (contract_id)
    JOIN player   p USING (player_id)
    WHERE cy.season = :season
      AND NOT c.is_synthetic
      AND p.position IS NOT NULL
)
SELECT position,
       pos_rank   AS rank,
       full_name  AS player,
       team_id    AS team,
       cap_number AS cap_hit
FROM ranked
WHERE pos_rank <= :top_n
ORDER BY position, pos_rank, full_name;
