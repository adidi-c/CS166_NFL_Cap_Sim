-- title: Traded with the whole division
-- question: Which teams have made a trade with every other team in their division?
-- features: relational division (NOT EXISTS inside NOT EXISTS)
-- param: since_year int 2002
SELECT t.team_id   AS team,
       t.full_name AS team_name,
       t.division,
       -- how many trades since since_year had this team and at least one division rival in them
       (SELECT COUNT(DISTINCT tt.trade_id)
        FROM trade_team tt
        JOIN trade tr ON tr.trade_id = tt.trade_id
        WHERE tt.team_id = t.team_id
          AND EXTRACT(YEAR FROM tr.trade_date) >= :since_year
          AND EXISTS (SELECT 1
                      FROM trade_team rival
                      JOIN team o ON o.team_id = rival.team_id
                      WHERE rival.trade_id = tt.trade_id
                        AND o.division = t.division
                        AND o.team_id <> t.team_id)) AS rival_trades
FROM team t
-- SQL has no "for all", so this asks it the other way round. Keep team t if there's no
-- rival o in its division that t has never traded with. The outer NOT EXISTS looks for
-- such a rival, and the inner one checks that no trade since since_year has both teams in it
WHERE NOT EXISTS (
    SELECT 1
    FROM team o
    WHERE o.division = t.division
      AND o.team_id <> t.team_id
      AND NOT EXISTS (
          SELECT 1
          FROM trade tr
          JOIN trade_team us   ON us.trade_id   = tr.trade_id AND us.team_id   = t.team_id
          JOIN trade_team them ON them.trade_id = tr.trade_id AND them.team_id = o.team_id
          WHERE EXTRACT(YEAR FROM tr.trade_date) >= :since_year
      )
)
ORDER BY t.division, t.team_id;
