-- title: Teams over next year's cap
-- question: Which teams are already over a season's cap with the contracts they've signed?
-- features: GROUP BY with HAVING SUM(...) > salary cap
-- param: season int 2027
-- adds up each team's signed contract years for the season and keeps only the teams whose
-- total is already past that season's cap. This only counts contracts, so it's not the same
-- as v_team_cap, which also adds dead money and OverTheCap's adjustments like rollover
SELECT cy.team_id                        AS team,
       t.full_name                       AS team_name,
       SUM(cy.cap_number)                AS committed,
       s.salary_cap,
       SUM(cy.cap_number) - s.salary_cap AS over_by
FROM contract_year cy
JOIN contract c USING (contract_id)
JOIN season   s ON s.season = cy.season
JOIN team     t ON t.team_id = cy.team_id
WHERE cy.season = :season
  AND NOT c.is_synthetic
GROUP BY cy.team_id, t.full_name, s.salary_cap
HAVING SUM(cy.cap_number) > s.salary_cap
ORDER BY over_by DESC;
