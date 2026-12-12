# data/

The data for the NFL Salary Cap Manager database in PostgreSQL. The CSVs here are the source of truth (the pipeline that generated them is gone), so edit
them directly if the data needs to change.

## SQL scripts

The scripts that build and load the database are in [../sql/](../sql/), and the checks are in
[../tests/](../tests/). The easiest way to build everything is the rebuild script, which drops the
database, loads every CSV below, adds the indexes and runs the checks:

```sh
scripts/rebuild.sh nflcap_dev            # about 5 seconds
scripts/rebuild.sh nflcap_dev --scale    # also loads synthetic/scale/ for the indexing tests
```

To run the steps by hand instead, run these from the repo root (the `\copy` paths are relative to it):

```sh
createdb nflcap_dev
psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/create_database.sql   # tables, views, constraints
psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/load.sql              # every CSV below + estimated rows
psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/load_scale.sql        # optional, synthetic/scale/
psql -X -v ON_ERROR_STOP=1 -d nflcap_dev -f sql/indexes.sql
psql -X -d nflcap_dev -f tests/verify.sql                             # 52 checks, read only
psql -X -d nflcap_dev -f tests/test_constraints.sql                   # 53 constraint tests, rolled back
```

## Layout

| Path | What it holds |
|------|---------------|
| `clean/` | Real data from nflverse, cleaned. One CSV per table. |
| `synthetic/` | Invented data for app features: users, saved scenarios, scenario moves, future draft picks, and sample dead money. Rows are marked `is_synthetic = true` where the table has that column. |
| `synthetic/scale/` | Bulk fake contracts (`contract_id >= 10000001`, `is_synthetic = true`, no `contract_type`) and their contract years for `EXPLAIN ANALYZE` comparisons. |
| `manual/` | Hand-entered reference data (yearly salary caps with sources, team code aliases, OTC's 2026 and 2027 cap space tables) that the clean tables were built from. These files are not loaded directly. |
| `MANIFEST.csv` | Where each raw nflverse file came from, with its download time, size, and SHA-256 hash. |

## Tables (approximate row counts)

| Table | Rows | Notes |
|-------|-----:|-------|
| `team` | 32 | Keyed by the current nflverse code (`LA` = Rams, `LV`, `LAC`). |
| `team_alias` | 90 | Maps old or alternate codes (`OAK`, `SD`, `STL`, ...) to `team_id`, depending on the season. |
| `season` | 63 | Salary cap for each season. 2027 and 2028 are projections (`cap_is_projected`). |
| `player` | 30.7k | `player_id` is the gsis_id when known, otherwise a prefixed surrogate (`OTC-`, `PFR-`, ...). |
| `contract` | 50.6k | Inferred contracts have NULL value fields. Filter with `NOT is_inferred`. |
| `contract_year` | 44.4k | Cap hit components per contract per season: 43.1k from OTC plus 1.3k estimated rows (`is_estimated`) derived at load time (not in any CSV) for active contracts, mostly 2026 rookies, that the source omits. |
| `dead_money` | 6 | Per-contract dead money. 6 made-up sample rows (see below); the app writes a row when it records a cut or trade. |
| `team_cap_report` | 64 | OverTheCap's 2026 (in-season) and 2027 (offseason) figures per team: dead money, active spending, rollover, effective cap space, player count. View `v_team_cap` combines everything into each team's cap sheet. Use its `reported_cap_space` for headline numbers and `cap_space` for before/after changes. |
| `roster_spot` | 36.2k | Player on a team in a given season. |
| `draft_pick` | 12.9k real + 672 synthetic future picks | |
| `trade` / `trade_team` / `trade_asset` | 1.7k / 3.4k / 5.0k | Each trade, the teams involved, and what changed hands. |
| `app_user` / `scenario` / `scenario_move` | 3 / 10 / 31 | All synthetic. Used by the scenario simulator. |

## Sources

- **nflverse** (<https://github.com/nflverse/nflverse-data>): players, contracts, contract years, rosters,
  draft picks and trades. The files were downloaded unchanged from the project's GitHub releases on
  2026-10-26 and are listed in `MANIFEST.csv` with their URL and SHA-256 hash. nflverse is released
  under the MIT License.
- **OverTheCap** (<https://overthecap.com>): the original source of the contract data, which nflverse
  redistributes. The 2026 and 2027 team cap figures (`team_cap_report`) and the projected 2027 cap were
  copied by hand from OverTheCap's public Salary Cap Space page on 2026-11-14 and 2026-11-15. No site
  was crawled.
- **NFL salary caps** (`season.salary_cap`) were entered by hand from the NFL's published
  announcements, with a source note on each row of `manual/salary_cap.csv`.

The data is used for academic, non-commercial work in CS 166 only. The project is not affiliated
with the NFL, nflverse or OverTheCap.

## How the synthetic data was made

Everything in `synthetic/` is made up and describes no real person. It was generated with a fixed
random seed (`numpy.random.default_rng(166)`), except `dead_money.csv`, which was written by hand.

- `app_user.csv`: the script made 40 fake users with `example.com` emails, random roles and
  favorite teams. We only need one of each role, so we kept three and renamed them after their
  role: `admin`, `analyst` and `fan` (display names Admin, Analyst and Fan, emails like
  `admin@example.com`). The random roles had no admin, so that one was set by hand. The app needs
  at least one admin to record real signings, cuts and trades. The ids are the original ones
  (2 for admin, 12 for analyst, 3 for fan).
- `scenario.csv`: what-if scenarios, each for one team and season (2026 or 2027). The script made
  120, which was a long list to scroll through as an admin, so we cut it down by hand to 10. We kept
  the ones the tests and demo use (5 and 92) plus a few others. When the users went down to three,
  every scenario whose owner was dropped was given to `analyst`, so Analyst has 7, Fan has 2 and
  Admin has 1. The ids are the original ones, so they skip around.
- `scenario_move.csv`: 1-5 moves per scenario (cut before June 1, cut after June 1, restructure).
  Each move targets a real, active contract with at least $1M on that team's cap that season. A
  restructure converts 50-90% of the base salary above $1M into bonus.
- `draft_pick_future.csv`: one pick per team per round (rounds 1-7) for the 2027-2029 drafts,
  672 picks. Every future-pick trade in `trade_asset` is replayed in date order to find each
  pick's current owner. `est_cap_value` is the median first-year cap number of real rookie
  contracts in that round over the last 3 drafts, grown by the average yearly cap growth since
  2011 (6.3%).
- `dead_money.csv`: 6 sample rows, so the table isn't empty before the app records any cuts or
  trades. The source has no dead money history. The rows use real 2024-2025 moves found in the
  contract and trade data: Russell Wilson (DEN, cut after June 1, split over 2024 and 2025),
  Daniel Jones (NYG) and Christian Wilkins (LV), both cut before June 1, and Kyle Dugger (NE) and
  Jonah Jackson (LA), both traded. Each amount is the contract's last listed yearly prorated bonus
  times the number of proration years left, so the amounts are estimates, not OverTheCap's actual
  figures. All rows fall in 2024-2025, so they don't add to OverTheCap's reported dead money for
  2026 and 2027.
- `scale/`: 66,697 extra contracts and 200,000 contract years for real players and teams, used
  only for indexing experiments. Contract ids are 10,000,001 and up, `is_synthetic` is true and
  `contract_type` and `status` are empty.

## Conventions

- Money is stored as whole dollars (`BIGINT`).
- Queries on real data should filter `NOT is_synthetic`.
- To change a table, update the database and the CSV together.
