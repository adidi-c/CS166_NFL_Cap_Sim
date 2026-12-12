-- title: Team cap summary
-- question: For a team and season, how much cap is used, how much of it is dead money, and how much room is left?
-- features: multi-table join (contract_year, contract, player, team, v_team_cap), SUM, COUNT, MAX
-- param: team text KC
-- param: season int 2026
-- one row for the team: add up its contract years for the season, then put that next to
-- the team's line in v_team_cap for dead money and cap space. cap_space is OverTheCap's
-- published number (the one the Cap Sheet tab leads with)
SELECT t.full_name                        AS team,
       v.season,
       COUNT(DISTINCT p.player_id)        AS players,
       SUM(cy.cap_number)                 AS active_cap,
       v.dead_money,
       SUM(cy.cap_number) + v.dead_money  AS total_cap,
       v.adjusted_cap,
       v.reported_cap_space               AS cap_space,
       MAX(cy.cap_number)                 AS biggest_cap_hit
FROM contract_year cy
JOIN contract   c USING (contract_id)
JOIN player     p USING (player_id)
JOIN team       t ON t.team_id = cy.team_id
JOIN v_team_cap v ON v.team_id = cy.team_id AND v.season = cy.season
WHERE cy.team_id = :'team'
  AND cy.season  = :season
  AND NOT c.is_synthetic
GROUP BY t.full_name, v.season, v.dead_money, v.adjusted_cap, v.reported_cap_space;
