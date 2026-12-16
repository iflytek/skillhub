#!/usr/bin/env bash
# Exercises the public Feishu adapter twice against a running SkillHub and the
# reference service in feishu-reference-service.py. No real Feishu credentials are
# used or required. Fails unless both rounds resolve to the same provider user.
# For all four public providers and rejection cases see docs/e2e.md, section 10.
#
# Required: a SkillHub instance configured with
#   OAUTH2_FEISHU_CLIENT_ID=feishu-mock-client
#   OAUTH2_FEISHU_CLIENT_SECRET=feishu-mock-secret
#   OAUTH2_FEISHU_AUTHORIZATION_URI=<reference>/authorize
#   OAUTH2_FEISHU_TOKEN_URI=<reference>/token
#   OAUTH2_FEISHU_USER_INFO_URI=<reference>/userinfo
#   OAUTH2_FEISHU_REDIRECT_URI=<public-base>/login/oauth2/code/feishu
# Set the same OAUTH2_FEISHU_REDIRECT_URI when starting the reference service.
set -euo pipefail

BASE_URL="${SKILLHUB_BASE_URL:-http://127.0.0.1:18095}"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

login_round() {
  local round="$1" jar="$TMP_DIR/jar-$1.txt" me
  curl -fsS -o /dev/null -c "$jar" -b "$jar" -L \
    "$BASE_URL/oauth2/authorization/feishu?returnTo=%2F"
  me="$(curl -fsS -c "$jar" -b "$jar" "$BASE_URL/api/v1/auth/me")"
  printf '%s' "$me" | python3 -c '
import json, sys
payload = json.load(sys.stdin)
data = payload.get("data") or {}
user = data.get("userId") or ""
provider = data.get("oauthProvider") or ""
if not user or provider != "feishu":
    raise SystemExit("round %s: missing user or unexpected provider" % sys.argv[1])
print(user)
' "$round"
}

first="$(login_round 1)"
second="$(login_round 2)"
if [ "$first" != "$second" ]; then
  echo "FAIL: repeated Feishu login resolved to different users" >&2
  exit 1
fi
echo "feishu reference login ok: provider=feishu same_user=true"
