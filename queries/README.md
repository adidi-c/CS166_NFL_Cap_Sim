# Report queries

Each file here is one report in the app's Reports tab. The app reads the comment lines at the top
of the file to know what to show, then runs the rest of the file as the query.

```sql
-- title: Short name shown in the list
-- question: The question this report answers
-- features: The SQL it shows off (join, aggregate, window function, ...)
-- param: team text KC
-- param: season int 2026
SELECT ... WHERE cy.team_id = :'team' AND cy.season = :season;
```

Each `-- param:` line is a name, a type (`text` or `int`) and a default value. In the SQL, text
params are written `:'name'` and numbers `:name`. That's psql's variable syntax, so every file
also runs straight from the command line:

```sh
psql -X -d nflcap_dev -v team=KC -v season=2026 -f queries/q1_team_cap.sql
```

Inside the app, the same placeholders are swapped for `?` and bound with a `PreparedStatement`,
so user input never gets pasted into the SQL. Avoid writing a colon followed by a letter anywhere
else in a file (comments included). `::casts` are fine.

## Queries

| Query | Question | SQL features | Course category | Rows (default params) |
|---|---|---|---|---|
| Q1 | For a team and season, how much cap is used, how much is dead money, and how much room is left? | Join of contract_year, contract, player, team and v_team_cap; SUM, COUNT, MAX | Multi-table join, aggregate | 1 |
| Q2 | Who are the biggest cap hits at each position in a season? | CTE; RANK() OVER (PARTITION BY position ORDER BY cap_number DESC) | Ranking (window function) | 130 |
| Q3 | Which teams are already over a season's cap with the contracts they've signed? | Join of contract_year, contract, season and team; GROUP BY with HAVING SUM(cap_number) > salary_cap | Aggregate | 10 |
| Q4 | Which players cost more than their own team's average cap hit? | Correlated subquery in WHERE and SELECT; AVG | Correlated subquery | 18 |
| Q5 | Which teams have made a trade with every other team in their division? | NOT EXISTS inside NOT EXISTS; scalar subquery for the trade count | Relational division (condition across all related records) | 8 |
| Q6 | Who is on a team's roster this season but has no contract for next season? | NOT EXISTS; LEFT JOIN | Additional (anti-join) | 53 |

## Notes

**Q3 and `v_team_cap` don't agree, on purpose.** Q3 finds 10 teams over the 2027 cap, but the view
shows 12 with negative 2027 cap space:

```sql
SELECT team_id, cap_space FROM v_team_cap WHERE season = 2027 AND cap_space < 0 ORDER BY cap_space;
```

Q3 only adds up signed contracts. The view also counts dead money and OverTheCap's adjustments.
The two extra teams are Tennessee (TEN, cap space -12,939,621) and Green Bay (GB, -6,394,145).
Both have contracts that fit under the cap and are pushed over by dead money: TEN has 28,063,434
of it and GB has 9,955,996.

**Q5 since 2015.** With `-v since_year=2015` only four teams are left, with these
`rival_trades` counts: NE 7, NYJ 5, CLE 4 and MIN 6. Kansas City isn't on the list for any year,
because it hasn't made a single trade with the Los Angeles Chargers (LAC) since 2002. It has
traded with the other two AFC West teams once each (Denver in 2021, Las Vegas in 2023).

**Why Q2 uses `RANK` and not `ROW_NUMBER`.** If two players are tied at the cutoff, `RANK` lists
both, while `ROW_NUMBER` would drop one of them more or less at random. There are no ties at the
cutoff in 2026, but other seasons have them. In 2025, for example, long snappers Josh Harris and
Zach Wood are tied for fifth at 1,455,000. Q2 returns 130 rows and not 150 (30 positions times 5)
because 8 rare position labels have fewer than 5 players with a 2026 cap hit: DL (4), IDL (2),
ILB (3), LT (1), NT (4), OL (4), RG (1) and RT (1).

**The left join in Q6.** `NOT c.is_synthetic` sits in the `ON` clause, not in `WHERE`. A player
can be on the roster without a contract year with that team for the season, and the left join
keeps him with an empty cap. For KC in 2026 that's 17 of the 53 players. In `WHERE`, the check
would come out unknown for those rows and throw them away, leaving 36.
