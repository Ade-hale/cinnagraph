#!/bin/sh
# Cinnagraph GitHub Action logic, kept in a plain script so it can be run
# and tested outside GitHub Actions (the composite action.yml just wires
# inputs to these environment variables).
#
#   INPUT_PATH        project dir to analyse           (default .)
#   INPUT_BASE_REF    git ref to diff against          (default: PR base,
#                     else HEAD~1; needs full history: fetch-depth: 0)
#   INPUT_COMMENT     "true" to comment the report on the PR (needs gh +
#                     GH_TOKEN with pull-requests: write)
#   INPUT_CHECK       "true" to also run the architecture guard; its exit
#                     code becomes this script's exit code
#   INPUT_CHECK_RULES extra check args, e.g. "--rule dependency-cycle=warn"
#   CINNAGRAPH_JAR    path to cinnagraph.jar           (required)
#   GITHUB_STEP_SUMMARY / GITHUB_BASE_REF / PR_NUMBER  set by Actions
set -u

path="${INPUT_PATH:-.}"
jar="${CINNAGRAPH_JAR:-}"
if [ -z "$jar" ] || [ ! -f "$jar" ]; then
  echo "cinnagraph: CINNAGRAPH_JAR not set or not a file: '$jar'" >&2
  exit 2
fi
if ! command -v java >/dev/null 2>&1; then
  echo "cinnagraph: java not on PATH (JDK 17+ required)" >&2
  exit 2
fi

base="${INPUT_BASE_REF:-}"
if [ -z "$base" ] && [ -n "${GITHUB_BASE_REF:-}" ]; then
  base="origin/$GITHUB_BASE_REF"
fi
if [ -z "$base" ]; then base="HEAD~1"; fi

report="$(mktemp)"
trap 'rm -f "$report"' EXIT INT TERM

{
  echo "## Cinnagraph diff-impact"
  echo
  echo "Base: \`$base\` · Path: \`$path\`"
  echo
} > "$report"

if ! java -jar "$jar" diff-impact "$path" --base "$base" --format markdown >> "$report"; then
  echo "cinnagraph: diff-impact failed (is '$base' fetched? use fetch-depth: 0)" >&2
  exit 2
fi

check_status=0
if [ "${INPUT_CHECK:-false}" = "true" ]; then
  {
    echo
    echo "## Cinnagraph check"
    echo
    echo '```'
  } >> "$report"
  # shellcheck disable=SC2086
  java -jar "$jar" check "$path" ${INPUT_CHECK_RULES:-} >> "$report" 2>&1
  check_status=$?
  echo '```' >> "$report"
fi

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  cat "$report" >> "$GITHUB_STEP_SUMMARY"
else
  cat "$report"
fi

if [ "${INPUT_COMMENT:-false}" = "true" ]; then
  if [ -z "${PR_NUMBER:-}" ]; then
    echo "cinnagraph: comment requested but PR_NUMBER is empty (not a PR event?)" >&2
    exit 2
  fi
  if ! command -v gh >/dev/null 2>&1; then
    echo "cinnagraph: comment requested but gh is not on PATH" >&2
    exit 2
  fi
  gh pr comment "$PR_NUMBER" --body-file "$report" || exit 2
fi

exit "$check_status"
