#!/bin/sh
# Keeps and brings back the site's database: snapshot.sh save|restore <name> [folder]
# The videos need no snapshot, since every take has respondents of its own; this is for
# starting from a database without the respondents earlier takes left behind.
set -e
PROJECT="${COMPOSE_PROJECT_NAME:-esurvey}"
URL="${SURVEY_URL:-http://localhost:8080}"
ACTION="$1"; NAME="$2"; FOLDER="${3:-$(dirname "$0")/../work/snapshots}"
[ -n "$NAME" ] || { echo "usage: snapshot.sh save|restore <name> [folder]" >&2; exit 2; }
mkdir -p "$FOLDER"
case "$ACTION" in
  save)
    docker exec "$PROJECT-db-1" pg_dump -U survey -Fc survey > "$FOLDER/$NAME.dump"
    ;;
  restore)
    [ -f "$FOLDER/$NAME.dump" ] || { echo "no snapshot $FOLDER/$NAME.dump" >&2; exit 1; }
    docker stop "$PROJECT-survey-1" > /dev/null
    # A survey's reporting schema hangs on the shared tables and may not be in the snapshot, so
    # those schemas go first; the snapshot brings back the ones it holds.
    docker exec "$PROJECT-db-1" psql -U survey -d survey -qtAc "select format('drop schema %I cascade;', nspname) from pg_namespace where nspname like 'report\_%'" \
      | docker exec -i "$PROJECT-db-1" psql -U survey -d survey -q
    docker exec -i "$PROJECT-db-1" pg_restore -U survey --clean --if-exists -d survey < "$FOLDER/$NAME.dump"
    docker start "$PROJECT-survey-1" > /dev/null
    tries=0
    until curl -fs -o /dev/null "$URL/q/health/ready"; do
      tries=$((tries + 1)); [ "$tries" -lt 90 ] || { echo "$URL is not ready" >&2; exit 1; }
      sleep 2
    done
    ;;
  *) echo "usage: snapshot.sh save|restore <name> [folder]" >&2; exit 2 ;;
esac
