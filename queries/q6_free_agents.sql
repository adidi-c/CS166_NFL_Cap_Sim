-- title: Upcoming free agents
-- question: Who is on a team's roster this season but has no contract for next season?
-- features: anti-join (NOT EXISTS), LEFT JOIN
-- param: team text KC
-- param: season int 2026
SELECT p.full_name    AS player,
       p.position,
       r.status       AS roster_status,
       cy.cap_number  AS this_season_cap
FROM roster_spot r
JOIN player p USING (player_id)
-- his cap hit with this team this season, if he has one. The is_synthetic check has to sit in the ON
-- clause. In the WHERE it would throw away the players with no contract year, which
-- would quietly turn this into an inner join
LEFT JOIN (contract_year cy
           JOIN contract c ON c.contract_id = cy.contract_id)
       ON c.player_id = r.player_id
      AND cy.season   = r.season
      AND cy.team_id  = r.team_id
      AND NOT c.is_synthetic
WHERE r.season  = :season
  AND r.team_id = :'team'
  -- anti-join, keep him only if no real contract covers next season
  AND NOT EXISTS (SELECT 1
                  FROM contract_year cy2
                  JOIN contract c2 ON c2.contract_id = cy2.contract_id
                  WHERE c2.player_id = r.player_id
                    AND cy2.season   = :season + 1
                    AND NOT c2.is_synthetic)
ORDER BY this_season_cap DESC NULLS LAST, player;
