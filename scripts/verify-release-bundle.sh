#!/bin/sh
# Release-side entry point for the release bundle check embedded in scripts/runtime.sh.
#
# Usage: verify-release-bundle.sh [--strict] [--expected <tag>] <compose> <env-template>
#
# Exit codes: 0 consistent (warnings allowed unless --strict), 1 inconsistent, 2 usage.
set -eu

usage() {
  cat <<'EOF'
Usage: verify-release-bundle.sh [--strict] [--expected <tag>] <compose> <env-template>

Checks the "# skillhub-bundle-version:" marker in two release bundle files.
  --strict           treat a missing or unrendered marker as an error
  --expected <tag>   require the bundle version to equal <tag>
EOF
}

here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
strict=false
expected=""

while [ "$#" -gt 0 ]; do
  case "$1" in
    --strict)
      strict=true
      shift
      ;;
    --expected)
      [ "$#" -ge 2 ] || { echo "Missing value for --expected" >&2; exit 2; }
      expected="$2"
      shift 2
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      echo "Unsupported argument: $1" >&2
      usage >&2
      exit 2
      ;;
    *)
      break
      ;;
  esac
done

if [ "$#" -ne 2 ]; then
  usage >&2
  exit 2
fi

compose_file="$1"
env_template="$2"
functions_file="$(mktemp)"
trap 'rm -f "$functions_file"' EXIT HUP INT TERM

sed -n '/^# BEGIN release bundle version check$/,/^# END release bundle version check$/p' \
  "$here/runtime.sh" >"$functions_file"
if ! grep -q '^verify_release_bundle()' "$functions_file"; then
  echo "ERROR: cannot extract verify_release_bundle from $here/runtime.sh" >&2
  exit 2
fi
# The extracted functions only read files and print; sourcing them keeps a single
# implementation shared with the bootstrapped runtime.
# shellcheck disable=SC1090
. "$functions_file"

verify_release_bundle "$compose_file" "$env_template" "$expected" "$strict"