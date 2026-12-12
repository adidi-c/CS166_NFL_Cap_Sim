# NFL Cap Manager

A Java desktop app for looking at and trying out NFL salary cap moves, backed by a PostgreSQL
database of real contracts. CS 166 final project.

## What's here

The database has about 50k real NFL contracts, 30k players and every trade since 2002 (from
nflverse and OverTheCap). The app sits on top of it with these tabs:

- **Cap Sheet**: one team's cap for a season, with every contract, dead money and cap space.
- **Players**: search players, see their contract history, and add, edit or delete players.
- **Transactions**: sign, cut, trade and restructure. Each move is one database transaction.
- **Scenarios**: stack up a few moves and see what they'd do to the cap, without saving anything.
- **Reports**: the SQL queries in `queries/`, with a box for each parameter.
- **Users**: admins add, edit and delete app users. Everyone else sees their own profile.

There are no passwords. When the app starts you pick a user. There are three, one for each role:
Admin, Analyst and Fan. Only Admin can change real data. The other two can look things up and build scenarios.

## Requirements

- PostgreSQL 15 or newer (we use 16)
- Java 21
- Maven 3.8 or newer
- bash, for the rebuild script (on Windows, use WSL: [install guide](https://learn.microsoft.com/en-us/windows/wsl/install))

The app connects over TCP, so your Postgres user needs a password. If `psql -h localhost` asks
for one and you don't have one yet:

```sh
psql -d postgres -c "ALTER ROLE <your user> PASSWORD '<a password>'"
```

## Build the database

From the repo root:

```sh
scripts/rebuild.sh nflcap_dev
```

This drops `nflcap_dev` if it exists, creates it again, loads everything in `data/`, adds the
indexes, and runs `tests/verify.sql`. It should end with `verify: 52/52 OK` after about 5
seconds. Run it again any time you want a clean copy.

Add `--scale` to also load about 267k fake contract rows. They're only there for the indexing
analysis, and the app's cap numbers ignore them either way.

To run the steps by hand instead, see [data/README.md](data/README.md). The constraint tests
are separate:

```sh
psql -X -d nflcap_dev -f tests/test_constraints.sql   # 53 tests, all rolled back
```

## Run the app

```sh
cp app/db.properties.example app/db.properties   # then fill in user and password
mvn -q -f app package
java -jar app/target/nflcap.jar
```

Start it from the repo root. That's where it looks for `app/db.properties` and the `queries/` folder.

`app/db.properties` is gitignored. You can also set `NFLCAP_URL`, `NFLCAP_USER` and
`NFLCAP_PASSWORD`, which take priority over the file. Queries are stopped after 30 seconds
(set `NFLCAP_TIMEOUT`, e.g. `60s`, to change that).

If something's off, the app says so when it starts:

- **"Can't reach the database"**: Postgres isn't running, or the url in `db.properties` is wrong.
- **"Can't log in"**: the user or password in `db.properties` is wrong.
- **"That database doesn't exist yet"**: run `scripts/rebuild.sh` with that name.

## Repo layout

| Folder | What's in it |
|---|---|
| `app/` | The Java app (Swing, JDBC). Database code is in `dao/` and `db/`, screens in `ui/` |
| `sql/` | Schema, load scripts and indexes |
| `queries/` | One `.sql` file per report. Each one also runs in psql (see [queries/README.md](queries/README.md)) |
| `tests/` | Data checks, constraint tests and SQL versions of the app's transactions |
| `scripts/` | `rebuild.sh` |
| `data/` | The CSVs the database is loaded from (see [data/README.md](data/README.md)) |

## Docs

- [data/README.md](data/README.md): where the data came from and how the fake data was made
- [queries/README.md](queries/README.md): how the report files work and how to run them in psql
