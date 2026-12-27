#!/bin/sh
# Makes videos: speaks the narration, records the pictures, joins them.
#   record.sh            every video
#   record.sh 2 5        only these
# Every take has respondents of its own, so the videos can be made in any order and again.
# WORK (default ../work) takes the takes, PYTHON a Python with the packages of
# requirements.txt, KOKORO_MODEL the folder with the voice model (default ./model), SURVEY_URL
# the Survey to record (default http://localhost:8080).
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
WORK="${WORK:-$HERE/../work}"
PYTHON="${PYTHON:-python3}"
BUILD="$HERE/../build"
SCRIPT="$HERE/../tutorial_scripts.md"
ORDER="1 2 3 4 5 6"

slug() {
  case "$1" in
    1) echo open-your-survey ;;      2) echo answer-the-questions ;;
    3) echo stop-and-come-back ;;    4) echo review-and-finish ;;
    5) echo your-report ;;           6) echo in-your-language ;;
    *) echo "there is no video $1" >&2; exit 2 ;;
  esac
}

mkdir -p "$WORK" "$BUILD"
[ -e "$HERE/node_modules" ] || npm --prefix "$HERE" install --silent
[ $# -eq 0 ] || ORDER="$*"
failed=""
for n in $ORDER; do
  nn=$(printf %02d "$n")
  name="$nn-$(slug "$n")"
  "$PYTHON" "$HERE/narrate.py" "$SCRIPT" "$n" "$WORK/$nn"
  if node "$HERE/record.mjs" "$WORK" "$n"; then
    "$PYTHON" "$HERE/assemble.py" "$WORK/$nn" "$BUILD/$name.mp4"
  else
    failed="$failed $n"
  fi
done
[ -z "$failed" ] || { echo "failed:$failed" >&2; exit 1; }
