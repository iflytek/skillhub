#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
VERIFY="$REPO_ROOT/scripts/verify-release-bundle.sh"
RENDER="$REPO_ROOT/scripts/render-release-bundle.sh"
TMP_DIRS=()

cleanup() {
  local d
  for d in "${TMP_DIRS[@]+"${TMP_DIRS[@]}"}"; do
    rm -rf "$d"
  done
}
trap cleanup EXIT

new_tmp() {
  local d
  d="$(mktemp -d)"
  TMP_DIRS+=("$d")
  echo "$d"
}

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

# write_bundle <dir> <compose-version|-> <env-version|->
# "-" writes a file without a marker; "@" writes the unrendered placeholder.
write_bundle() {
  local dir="$1" compose_version="$2" env_version="$3"
  local compose="$dir/compose.release.yml" env_file="$dir/.env.release.example"
  {
    if [ "$compose_version" = "@" ]; then
      echo "# skillhub-bundle-version: @SKILLHUB_RELEASE_TAG@"
    elif [ "$compose_version" != "-" ]; then
      echo "# skillhub-bundle-version: $compose_version"
    fi
    echo "services: {}"
  } >"$compose"
  {
    if [ "$env_version" = "@" ]; then
      echo "# skillhub-bundle-version: @SKILLHUB_RELEASE_TAG@"
    elif [ "$env_version" != "-" ]; then
      echo "# skillhub-bundle-version: $env_version"
    fi
    echo "SKILLHUB_VERSION=latest"
  } >"$env_file"
}

expect_ok() {
  local label="$1" dir="$2"; shift 2
  if ! out=$(sh "$VERIFY" "$@" "$dir/compose.release.yml" "$dir/.env.release.example" 2>&1); then
    fail "$label: expected success, got exit $? and output: $out"
  fi
  echo "ok: $label"
}

expect_fail() {
  local label="$1" want="$2" dir="$3"; shift 3
  set +e
  out=$(sh "$VERIFY" "$@" "$dir/compose.release.yml" "$dir/.env.release.example" 2>&1)
  status=$?
  set -e
  [ "$status" -eq 1 ] || fail "$label: expected exit 1, got $status: $out"
  case "$out" in
    *"$want"*) ;;
    *) fail "$label: output did not contain '$want': $out" ;;
  esac
  echo "ok: $label"
}

dir="$(new_tmp)"
write_bundle "$dir" v0.2.31 v0.2.31
expect_ok "matching markers" "$dir" --expected v0.2.31
expect_fail "requested version differs" "'v0.2.30' was requested" "$dir" --expected v0.2.30

dir="$(new_tmp)"
write_bundle "$dir" v0.2.31 v0.2.30
expect_fail "files from different releases" "mixes versions" "$dir"

dir="$(new_tmp)"
write_bundle "$dir" - -
expect_ok "legacy bundle without markers warns" "$dir"
grep -q 'WARN: release bundle has no rendered version marker' <<<"$out" || fail "missing legacy warning"
expect_fail "strict rejects unmarked bundle" "no rendered version marker" "$dir" --strict

dir="$(new_tmp)"
write_bundle "$dir" @ @
expect_ok "unrendered placeholder warns" "$dir" --expected v0.2.31
grep -q 'WARN: release bundle has no rendered version marker' <<<"$out" || fail "missing placeholder warning"
expect_fail "strict rejects placeholder" "no rendered version marker" "$dir" --strict

dir="$(new_tmp)"
write_bundle "$dir" v0.2.31 -
expect_ok "one-sided marker warns" "$dir"
grep -q 'has a version marker in only one file' <<<"$out" || fail "missing one-sided warning"
expect_fail "strict rejects one-sided marker" "only one file" "$dir" --strict

set +e
missing_out=$(sh "$VERIFY" --expected v0.2.31 "$dir/absent-compose.yml" "$dir/absent.env" 2>&1)
missing_status=$?
set -e
[ "$missing_status" -eq 1 ] || fail "unreadable bundle: expected exit 1, got $missing_status"
grep -q 'cannot read release bundle files' <<<"$missing_out" || fail "unreadable bundle: missing error"
echo "ok: unreadable bundle files fail closed"

if sh "$VERIFY" "$dir/compose.release.yml" >/dev/null 2>&1; then
  fail "usage check: expected exit 2 with one file"
else
  status=$?
  [ "$status" -eq 2 ] || fail "usage check: expected exit 2, got $status"
fi
echo "ok: usage rejects missing file argument"

run_dir="$(new_tmp)"
render_dir="$run_dir/rendered"
sh "$RENDER" v9.9.9 "$render_dir" >/dev/null
sh "$VERIFY" --strict --expected v9.9.9 \
  "$render_dir/compose.release.yml" "$render_dir/.env.release.example" >/dev/null
[ -f "$render_dir/release-bundle.json" ] || fail "render: manifest missing"
grep -q '"tag": "v9.9.9"' "$render_dir/release-bundle.json" || fail "render: manifest tag wrong"
[ "$(head -n 1 "$render_dir/runtime.sh")" = "#!/bin/sh" ] || fail "render: runtime.sh shebang lost"
grep -q '@SKILLHUB_RELEASE_TAG@' "$render_dir/compose.release.yml" && fail "render: placeholder left behind"
grep -q '@SKILLHUB_RELEASE_TAG@' "$render_dir/runtime.sh" && fail "render: runtime placeholder left behind"
grep -q '@SKILLHUB_RELEASE_TAG@' "$REPO_ROOT/compose.release.yml" || fail "render: source compose marker was modified"
echo "ok: render substitutes the tag in all three files"

rendered_functions="$run_dir/rendered-functions.sh"
sed -n '/^# BEGIN release bundle version check$/,/^# END release bundle version check$/p' \
  "$render_dir/runtime.sh" >"$rendered_functions"
if ! rendered_out=$(sh -c '. "$1"; verify_release_bundle "$2" "$3" v9.9.9 true' _ \
  "$rendered_functions" "$render_dir/compose.release.yml" "$render_dir/.env.release.example" 2>&1); then
  fail "rendered runtime marker check: expected success, got: $rendered_out"
fi
case "$rendered_out" in
  *"Release bundle version: v9.9.9"*) ;;
  *) fail "rendered runtime marker check: missing version output: $rendered_out" ;;
esac
case "$rendered_out" in
  *"WARN:"*|*"ERROR:"*) fail "rendered runtime marker check: unexpected warning/error: $rendered_out" ;;
esac
echo "ok: rendered runtime recognises its own bundle marker"

for bad in latest edge '../escape'; do
  if sh "$RENDER" "$bad" "$run_dir/rejected" >/dev/null 2>&1; then
    fail "render: accepted unsupported tag $bad"
  fi
done
echo "ok: render rejects moving aliases and path-like tags"

sh -n "$REPO_ROOT/scripts/runtime.sh" || fail "runtime.sh syntax"
sh -n "$VERIFY" || fail "verify-release-bundle.sh syntax"
sh -n "$RENDER" || fail "render-release-bundle.sh syntax"
echo "ok: shell syntax"

echo "runtime bundle version checks passed"