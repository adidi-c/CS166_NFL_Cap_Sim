-- title: Above their team's average
-- question: Which players cost more than their own team's average cap hit?
-- features: correlated subquery
-- param: team text KC
-- param: season int 2026
SELECT p.full_name     AS player,
       p.position,
       cy.cap_number   AS cap_hit,
       -- same subquery as in the WHERE, shown so you can see what each player is compared to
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
WHERE cy.team_id = :'team'
  AND cy.season  = :season
  AND NOT c.is_synthetic
  -- the inner query is correlated: it reads cy.team_id and cy.season from the outer row,
  -- so it works out the average for whichever team and season that row belongs to
  AND cy.cap_number > (SELECT AVG(cy2.cap_number)
                       FROM contract_year cy2
                       JOIN contract c2 USING (contract_id)
                       WHERE cy2.team_id = cy.team_id
                         AND cy2.season  = cy.season
                         AND NOT c2.is_synthetic)
ORDER BY cap_hit DESC;
