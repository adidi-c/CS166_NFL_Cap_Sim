#!/usr/bin/env bash
# Drops a database and builds it again from scratch: schema, data, indexes, then the checks.
#
#   scripts/rebuild.sh <dbname> [--scale] [--no-indexes]
#
#   --scale        also load the ~267k synthetic rows used for the indexing analysis
#   --no-indexes   skip sql/indexes.sql (for "before" timings)
#
# Works from any folder. Connects the same way psql does, so PGHOST, PGUSER and ~/.pgpass apply.

set -euo pipefail

usage() {
    echo "usage: scripts/rebuild.sh <dbname> [--scale] [--no-indexes]" >&2
    exit 2
}

db=""
scale=false
indexes=true
for arg in "$@"; do
    case "$arg" in
        --scale)      scale=true ;;
        --no-indexes) indexes=false ;;
        -*)           usage ;;
        *)            [[ -z "$db" ]] || usage; db="$arg" ;;
    esac
done
[[ -n "$db" ]] || usage
case "$db" in
    postgres|template0|template1)
        echo "refusing to drop $db" >&2
        exit 2 ;;
esac

# the \copy paths in load.sql are relative to the repo root
cd "$(dirname "$0")/.."

start=$SECONDS
run() { psql -X -q -v ON_ERROR_STOP=1 -d "$db" "$@"; }

echo "rebuilding $db"
dropdb --if-exists "$db"
createdb "$db"
run -f sql/create_database.sql
run -f sql/load.sql > /dev/null
if $scale; then
    echo "loading the scale rows"
    run -f sql/load_scale.sql
fi
if $indexes; then
    run -f sql/indexes.sql > /dev/null
    run -c 'ANALYZE'
fi

# verify.sql prints one row per check ending in OK or FAIL
if [[ -f tests/verify.sql ]]; then
    out=$(psql -X -d "$db" -f tests/verify.sql)
    ok=$(grep -cE '\| OK *$' <<< "$out" || true)
    total=$(grep -cE '\| (OK|FAIL) *$' <<< "$out" || true)
    echo "verify: $ok/$total OK"
    if [[ "$ok" != "$total" || "$total" == 0 ]]; then
        grep -E '\| FAIL *$' <<< "$out" >&2 || true
        echo "some checks failed, see above (full output: psql -X -d $db -f tests/verify.sql)" >&2
        exit 1
    fi
fi

echo "done in $((SECONDS - start))s"
