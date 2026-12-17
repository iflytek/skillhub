#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SCRIPT="$REPO_ROOT/scripts/validate-release-config.sh"

# Isolate from ambient SKILLHUB_* environment: validate-release-config.sh and
# docker compose both inherit shell variables, which would otherwise satisfy
# requirements the fixture env file intentionally leaves unset.
unset SKILLHUB_ENTERPRISE_DINGTALK_LOGIN_ENABLED SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED SKILLHUB_IDENTITY_DIRECTORY_PULL_SCHEDULING_ENABLED
unset SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ENABLED \
      SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ORGANIZATION_ID \
      SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_ID \
      SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_SECRET 2>/dev/null || true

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

write_env() {
  local file="$1"
  local secret="${2:-}"
  local include_secret="${3:-yes}"
  cat >"$file" <<EOF
SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com
POSTGRES_DB=skillhub
POSTGRES_USER=skillhub
POSTGRES_PASSWORD=strong-postgres-password
SESSION_COOKIE_SECURE=true
BOOTSTRAP_ADMIN_ENABLED=false
SKILLHUB_TRUST_FORWARDED_PROTO=false
SKILLHUB_BUILTIN_SKILLS_ENABLED=true
SKILLHUB_STORAGE_PROVIDER=s3
SKILLHUB_STORAGE_S3_ENDPOINT=https://storage.example.com
SKILLHUB_STORAGE_S3_BUCKET=skillhub
SKILLHUB_STORAGE_S3_ACCESS_KEY=release-access-key
SKILLHUB_STORAGE_S3_SECRET_KEY=release-secret-key
SKILLHUB_STORAGE_S3_REGION=us-east-1
SKILLHUB_STORAGE_S3_FORCE_PATH_STYLE=false
SKILLHUB_STORAGE_S3_AUTO_CREATE_BUCKET=false
EOF
  if [[ "$include_secret" == "yes" ]]; then
    printf 'SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=%s\n' "$secret" >>"$file"
  fi
}

expect_fail() {
  local file="$1"
  local expected="$2"
  local output
  if output="$("$SCRIPT" "$file" 2>&1)"; then
    fail "expected validation to fail for $file"
  fi
  if [[ "$output" != *"$expected"* ]]; then
    fail "expected output to contain '$expected', got: $output"
  fi
}

tmp="$(new_tmp)"

valid_env="$tmp/valid.env"
write_env "$valid_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING=true" >>"$valid_env"
"$SCRIPT" "$valid_env" >/dev/null

# The S3 client supports the default credential chain when both static keys are absent.
iam_env="$tmp/iam.env"
write_env "$iam_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_STORAGE_S3_ACCESS_KEY=' 'SKILLHUB_STORAGE_S3_SECRET_KEY=' >>"$iam_env"
"$SCRIPT" "$iam_env" >/dev/null

partial_s3_key_env="$tmp/partial-s3-key.env"
write_env "$partial_s3_key_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_STORAGE_S3_SECRET_KEY=' >>"$partial_s3_key_env"
expect_fail "$partial_s3_key_env" "SKILLHUB_STORAGE_S3_SECRET_KEY is required"

partial_s3_secret_env="$tmp/partial-s3-secret.env"
write_env "$partial_s3_secret_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_STORAGE_S3_ACCESS_KEY=' >>"$partial_s3_secret_env"
expect_fail "$partial_s3_secret_env" "SKILLHUB_STORAGE_S3_ACCESS_KEY is required"

# Use only a synthetic env file and verify the actual rendered Server environment.
directory_env="$tmp/directory.env"
write_env "$directory_env" "release-download-secret-32-bytes-minimum"
for mode in default users-only groups-enabled; do
  case "$mode" in
    default) ;;
    users-only)
      printf '%s\n' \
        'SKILLHUB_IDENTITY_DIRECTORY_ENABLED=true' \
        'SKILLHUB_IDENTITY_DIRECTORY_ORGANIZATION_ALLOWLIST=p2-test-a,p2-test-b' >>"$directory_env"
      ;;
    groups-enabled)
      printf '%s\n' \
        'SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED=true' \
        'SKILLHUB_IDENTITY_DIRECTORY_MAX_GROUP_MEMBERS=27' >>"$directory_env"
      ;;
  esac
  docker compose --env-file "$directory_env" -f "$REPO_ROOT/compose.release.yml" config --format json \
    >"$tmp/compose-directory.json"
  python3 - "$tmp/compose-directory.json" "$mode" <<'CHECK'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as config:
    server = json.load(config)["services"]["server"]["environment"]
mode = sys.argv[2]
prefix = "SKILLHUB_IDENTITY_DIRECTORY_"
assert server[prefix + "ENABLED"] == ("false" if mode == "default" else "true")
assert server[prefix + "GROUPS_ENABLED"] == ("true" if mode == "groups-enabled" else "false")
assert server[prefix + "ORGANIZATION_ALLOWLIST"] == ("" if mode == "default" else "p2-test-a,p2-test-b")
assert server[prefix + "MAX_GROUP_MEMBERS"] == ("27" if mode == "groups-enabled" else "1000")
CHECK
done

invalid_groups_env="$tmp/invalid-groups.env"
write_env "$invalid_groups_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED=maybe" >>"$invalid_groups_env"
expect_fail "$invalid_groups_env" "SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED must be true or false"

feishu_directory_env="$tmp/feishu-directory.env"
write_env "$feishu_directory_env" "release-download-secret-32-bytes-minimum"
feishu_directory_prefix=SKILLHUB_IDENTITY_FEISHU_DIRECTORY_
for mode in default enabled; do
  if [[ "$mode" == enabled ]]; then
    printf '%s\n' "${feishu_directory_prefix}ENABLED=true" >>"$feishu_directory_env"
    for pair in ORGANIZATION_ID=p2b-organization APP_ID=cli_fixture APP_SECRET=fixture-secret; do
      expect_fail "$feishu_directory_env" "${feishu_directory_prefix}${pair%%=*}"
      printf '%s\n' "${feishu_directory_prefix}$pair" >>"$feishu_directory_env"
    done
  fi
  "$SCRIPT" "$feishu_directory_env" >/dev/null
  env -u SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ENABLED \
      -u SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ORGANIZATION_ID \
      -u SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_ID \
      -u SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_SECRET \
      docker compose --env-file "$feishu_directory_env" -f "$REPO_ROOT/compose.release.yml" config --format json \
    >"$tmp/compose-feishu-directory.json"
  python3 - "$tmp/compose-feishu-directory.json" "$mode" <<'CHECK'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as config:
    server = json.load(config)["services"]["server"]["environment"]
enabled = sys.argv[2] == "enabled"
prefix = "SKILLHUB_IDENTITY_FEISHU_DIRECTORY_"
assert server[prefix + "ENABLED"] == ("true" if enabled else "false")
assert server[prefix + "ORGANIZATION_ID"] == ("p2b-organization" if enabled else "")
assert server[prefix + "APP_ID"] == ("cli_fixture" if enabled else "")
assert server[prefix + "APP_SECRET"] == ("fixture-secret" if enabled else "")
CHECK
done

# Keep existing installs on the default and forward overrides from .env.release.
overview_env="$tmp/overview.env"
write_env "$overview_env" "release-download-secret-32-bytes-minimum"
for overview_limit in 20000 1280; do
  if [[ "$overview_limit" != 20000 ]]; then
    printf 'SKILLHUB_PUBLISH_OVERVIEW_MAX_LENGTH=%s\n' "$overview_limit" >>"$overview_env"
  fi
  env -u SKILLHUB_PUBLISH_OVERVIEW_MAX_LENGTH \
    docker compose --env-file "$overview_env" -f "$REPO_ROOT/compose.release.yml" config --format json \
    >"$tmp/compose-overview.json"
  python3 - "$tmp/compose-overview.json" "$overview_limit" <<'CHECK'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as config:
    server = json.load(config)["services"]["server"]["environment"]
assert server.get("SKILLHUB_PUBLISH_OVERVIEW_MAX_LENGTH") == sys.argv[2], server.get("SKILLHUB_PUBLISH_OVERVIEW_MAX_LENGTH")
CHECK
done

compose_default_redirect="$tmp/compose-default-redirect.txt"
SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=release-download-secret-32-bytes-minimum \
SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com \
  docker compose -f "$REPO_ROOT/compose.release.yml" config \
  | grep -A1 'OAUTH2_FEISHU_REDIRECT_URI:' >"$compose_default_redirect"
grep -Fq 'https://skillhub.example.com/login/oauth2/code/feishu' "$compose_default_redirect" \
  || fail "compose must derive the default Feishu redirect URI from SKILLHUB_PUBLIC_BASE_URL"

# Compose overrides the image HEALTHCHECK. Debian nginx provides curl but not
# wget, and the Debian python scanner image provides python but neither tool.
# Keep each release probe aligned with the executable available in its image.
compose_healthchecks="$tmp/compose-healthchecks.json"
SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=release-download-secret-32-bytes-minimum \
  docker compose -f "$REPO_ROOT/compose.release.yml" config --format json \
  >"$compose_healthchecks"
python3 - "$compose_healthchecks" <<'PY'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    healthchecks = json.load(source)["services"]

expected_web = ["CMD", "curl", "-fsS", "http://127.0.0.1/nginx-health"]
web_healthcheck = healthchecks["web"]["healthcheck"]["test"]
assert web_healthcheck == expected_web, web_healthcheck

expected_scanner = [
    "CMD",
    "python",
    "-c",
    "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/health', timeout=2).read()",
]
scanner_healthcheck = healthchecks["skill-scanner"]["healthcheck"]["test"]
assert scanner_healthcheck == expected_scanner, scanner_healthcheck
PY

# Preserve empty device overrides so the backend derives /device from the public
# URL, including a deployment sub-path, rather than forcing a root-level route.
for device_override in '' ' ' 'https://login.example.com/custom/device'; do
  DEVICE_AUTH_VERIFICATION_URI="$device_override" \
  SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=release-download-secret-32-bytes-minimum \
  SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/portal \
    docker compose -f "$REPO_ROOT/compose.release.yml" config --format json \
    >"$tmp/compose-device.json"
  python3 - "$tmp/compose-device.json" "$device_override" <<'PY'
import json
import sys
with open(sys.argv[1]) as source:
    environment = json.load(source)["services"]["server"]["environment"]
assert environment["DEVICE_AUTH_VERIFICATION_URI"] == sys.argv[2]
assert environment["SKILLHUB_PUBLIC_BASE_URL"] == "https://skillhub.example.com/portal"
PY
done

for device_override in '' '   ' '/portal/device' 'https://login.example.com/custom/device?source=cli#confirm'; do
  device_env="$tmp/device-valid.env"
  write_env "$device_env" "release-download-secret-32-bytes-minimum"
  printf 'DEVICE_AUTH_VERIFICATION_URI=%s\n' "$device_override" >>"$device_env"
  "$SCRIPT" "$device_env" >/dev/null
done

for device_override in 'javascript:alert(1)' '//login.example.com/device' 'https:///device' \
  'https://user:secret@example.com/device' 'https://skills.example.com/invalid path'; do
  device_env="$tmp/device-invalid.env"
  write_env "$device_env" "release-download-secret-32-bytes-minimum"
  printf 'DEVICE_AUTH_VERIFICATION_URI=%s\n' "$device_override" >>"$device_env"
  expect_fail "$device_env" "DEVICE_AUTH_VERIFICATION_URI"
done

valid_feishu_env="$tmp/valid-feishu.env"
write_env "$valid_feishu_env" "release-download-secret-32-bytes-minimum"
cat >>"$valid_feishu_env" <<'EOF'
OAUTH2_FEISHU_CLIENT_ID=cli_test
OAUTH2_FEISHU_CLIENT_SECRET=secret_test
OAUTH2_FEISHU_PROTOCOL_VERSION=v2
OAUTH2_FEISHU_AUTHORIZATION_URI=https://accounts.feishu.cn/open-apis/authen/v1/authorize
OAUTH2_FEISHU_TOKEN_URI=https://open.feishu.cn/open-apis/authen/v2/oauth/token
OAUTH2_FEISHU_USER_INFO_URI=https://open.feishu.cn/open-apis/authen/v1/user_info
OAUTH2_FEISHU_REDIRECT_URI=http://127.0.0.1:55041/login/oauth2/code/feishu
EOF
"$SCRIPT" "$valid_feishu_env" >/dev/null

invalid_feishu_protocol_env="$tmp/invalid-feishu-protocol.env"
write_env "$invalid_feishu_protocol_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "OAUTH2_FEISHU_PROTOCOL_VERSION=v1" >>"$invalid_feishu_protocol_env"
expect_fail "$invalid_feishu_protocol_env" "OAUTH2_FEISHU_PROTOCOL_VERSION must be either v2 or v3"

invalid_feishu_endpoint_env="$tmp/invalid-feishu-endpoint.env"
write_env "$invalid_feishu_endpoint_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "OAUTH2_FEISHU_TOKEN_URI=https://open.feishu.cn/oauth/token?tenant=prod" >>"$invalid_feishu_endpoint_env"
expect_fail "$invalid_feishu_endpoint_env" "OAUTH2_FEISHU_TOKEN_URI must not contain a query"

invalid_feishu_redirect_env="$tmp/invalid-feishu-redirect.env"
write_env "$invalid_feishu_redirect_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "OAUTH2_FEISHU_REDIRECT_URI=https://skillhub.example.com/login/oauth2/code/feishu?bad=1" >>"$invalid_feishu_redirect_env"
expect_fail "$invalid_feishu_redirect_env" "OAUTH2_FEISHU_REDIRECT_URI must not contain a query"

valid_dingtalk_env="$tmp/valid-dingtalk.env"
write_env "$valid_dingtalk_env" "release-download-secret-32-bytes-minimum"
cat >>"$valid_dingtalk_env" <<'EOF'
OAUTH2_DINGTALK_CLIENT_ID=ding-test
OAUTH2_DINGTALK_CLIENT_SECRET=dingtalk-test-secret
OAUTH2_DINGTALK_AUTHORIZE_URI=https://login.dingtalk.com
OAUTH2_DINGTALK_BASE_URI=https://api.dingtalk.com
OAUTH2_DINGTALK_REDIRECT_URI=https://skillhub.example.com/login/oauth2/code/dingtalk
EOF
"$SCRIPT" "$valid_dingtalk_env" >/dev/null

invalid_dingtalk_base_env="$tmp/invalid-dingtalk-base.env"
write_env "$invalid_dingtalk_base_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "OAUTH2_DINGTALK_BASE_URI=https://api.dingtalk.com/" >>"$invalid_dingtalk_base_env"
expect_fail "$invalid_dingtalk_base_env" "OAUTH2_DINGTALK_BASE_URI must not have a trailing slash"

invalid_dingtalk_redirect_env="$tmp/invalid-dingtalk-redirect.env"
write_env "$invalid_dingtalk_redirect_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "OAUTH2_DINGTALK_REDIRECT_URI=https://skillhub.example.com/callback?bad=1" >>"$invalid_dingtalk_redirect_env"
expect_fail "$invalid_dingtalk_redirect_env" "OAUTH2_DINGTALK_REDIRECT_URI must not contain a query"

disabled_builtin_skills_env="$tmp/disabled-builtin-skills.env"
write_env "$disabled_builtin_skills_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_BUILTIN_SKILLS_ENABLED=false" >>"$disabled_builtin_skills_env"
"$SCRIPT" "$disabled_builtin_skills_env" >/dev/null

relative_api_base_env="$tmp/relative-api-base.env"
write_env "$relative_api_base_env" "release-download-secret-32-bytes-minimum"
printf 'SKILLHUB_WEB_API_BASE_URL=/skillhub\n' >>"$relative_api_base_env"
"$SCRIPT" "$relative_api_base_env" >/dev/null

sub_path_env="$tmp/sub-path.env"
write_env "$sub_path_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' \
  'SKILLHUB_WEB_BASE_PATH=/skillhub/' \
  'SKILLHUB_WEB_API_BASE_URL=/skillhub' \
  'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/skillhub' \
  >"$tmp/sub-path-overrides"
cat "$tmp/sub-path-overrides" >>"$sub_path_env"
"$SCRIPT" "$sub_path_env" >/dev/null

missing_public_sub_path_env="$tmp/missing-public-sub-path.env"
write_env "$missing_public_sub_path_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' \
  'SKILLHUB_WEB_BASE_PATH=/skillhub/' \
  'SKILLHUB_WEB_API_BASE_URL=/skillhub' \
  >>"$missing_public_sub_path_env"
expect_fail "$missing_public_sub_path_env" "SKILLHUB_PUBLIC_BASE_URL path"

# A public URL that merely ends with the base path but serves it under a different path
# (/other/skillhub) must be rejected: suffix match is not enough, the path must be exact.
wrong_public_path_env="$tmp/wrong-public-path.env"
write_env "$wrong_public_path_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' \
  'SKILLHUB_WEB_BASE_PATH=/skillhub/' \
  'SKILLHUB_WEB_API_BASE_URL=/skillhub' \
  'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/other/skillhub' \
  >>"$wrong_public_path_env"
expect_fail "$wrong_public_path_env" "must equal SKILLHUB_WEB_BASE_PATH without its trailing slash"

# A query or fragment in SKILLHUB_PUBLIC_BASE_URL corrupts concatenated URLs
# (e.g. ${SKILLHUB_PUBLIC_BASE_URL}/cli/auth). Reject it independently of the
# base path, so even a root deployment (no SKILLHUB_WEB_BASE_PATH) is covered.
public_query_env="$tmp/public-query.env"
write_env "$public_query_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/skillhub?ref=1' \
  >>"$public_query_env"
expect_fail "$public_query_env" "must not contain a query"

public_fragment_env="$tmp/public-fragment.env"
write_env "$public_fragment_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com#frag' \
  >>"$public_fragment_env"
expect_fail "$public_fragment_env" "must not contain a query"

# A scheme with no host (https://) passes a naive prefix check but concatenates
# into an invalid URL like https:///cli/auth. Must be rejected.
public_no_host_env="$tmp/public-no-host.env"
write_env "$public_no_host_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_PUBLIC_BASE_URL=https://' >>"$public_no_host_env"
expect_fail "$public_no_host_env" "must include a host"

# Base path format must be rejected here, matching the runtime entrypoint check,
# rather than passing config validation and only failing at container start.
dot_segment_base_env="$tmp/dot-segment-base.env"
write_env "$dot_segment_base_env" "release-download-secret-32-bytes-minimum"
printf 'SKILLHUB_WEB_BASE_PATH=/foo/../bar/\n' >>"$dot_segment_base_env"
expect_fail "$dot_segment_base_env" "must not contain '.' or '..' path segments"

double_slash_base_env="$tmp/double-slash-base.env"
write_env "$double_slash_base_env" "release-download-secret-32-bytes-minimum"
printf 'SKILLHUB_WEB_BASE_PATH=/foo//bar/\n' >>"$double_slash_base_env"
expect_fail "$double_slash_base_env" "SKILLHUB_WEB_BASE_PATH contains unsupported characters"

missing_trailing_base_env="$tmp/missing-trailing-base.env"
write_env "$missing_trailing_base_env" "release-download-secret-32-bytes-minimum"
printf 'SKILLHUB_WEB_BASE_PATH=/skillhub\n' >>"$missing_trailing_base_env"
expect_fail "$missing_trailing_base_env" "must be '/' or start and end with '/'"

# A base path whose first segment collides with a server Nginx location (/api/,
# /oauth2/, ...) must be rejected: it would shadow the real route and break the app.
for reserved in /api/ /oauth2/ /login/ /assets/ /registry/ /nginx-health/ /.well-known/ /runtime-config.js/ /api/nested/ /_skillhub-analytics/ /_skillhub-analytics/nested/; do
  reserved_base_env="$tmp/reserved-base.env"
  write_env "$reserved_base_env" "release-download-secret-32-bytes-minimum"
  printf 'SKILLHUB_WEB_BASE_PATH=%s\n' "$reserved" >>"$reserved_base_env"
  expect_fail "$reserved_base_env" "reserved by the SkillHub server"
done

# A same-origin API base that disagrees with the web base path routes to the wrong prefix.
mismatch_api_base_env="$tmp/mismatch-api-base.env"
write_env "$mismatch_api_base_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' \
  'SKILLHUB_WEB_BASE_PATH=/skillhub/' \
  'SKILLHUB_WEB_API_BASE_URL=/other' \
  'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/skillhub' \
  >>"$mismatch_api_base_env"
expect_fail "$mismatch_api_base_env" "must equal SKILLHUB_WEB_BASE_PATH without its trailing slash"

missing_env="$tmp/missing.env"
write_env "$missing_env" "" no
expect_fail "$missing_env" "SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET is required"

placeholder_env="$tmp/placeholder.env"
write_env "$placeholder_env" "change-me-in-production"
expect_fail "$placeholder_env" "SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET still uses placeholder/default value"

short_env="$tmp/short.env"
write_env "$short_env" "too-short"
expect_fail "$short_env" "SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET must be at least 32 characters"

invalid_forwarded_proto_env="$tmp/invalid-forwarded-proto.env"
write_env "$invalid_forwarded_proto_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_TRUST_FORWARDED_PROTO=yes" >>"$invalid_forwarded_proto_env"
expect_fail "$invalid_forwarded_proto_env" "SKILLHUB_TRUST_FORWARDED_PROTO must be true or false"

invalid_builtin_skills_env="$tmp/invalid-builtin-skills.env"
write_env "$invalid_builtin_skills_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_BUILTIN_SKILLS_ENABLED=yes" >>"$invalid_builtin_skills_env"
expect_fail "$invalid_builtin_skills_env" "SKILLHUB_BUILTIN_SKILLS_ENABLED must be true or false"

valid_redis_cluster_env="$tmp/valid-redis-cluster.env"
write_env "$valid_redis_cluster_env" "release-download-secret-32-bytes-minimum"
cat >>"$valid_redis_cluster_env" <<'EOF'
SPRING_DATA_REDIS_CLUSTER_NODES=redis-a.example.com:6379,redis-b.example.com:6380
SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS=5
SPRING_DATA_REDIS_SSL_ENABLED=true
EOF
"$SCRIPT" "$valid_redis_cluster_env" >/dev/null

invalid_redis_cluster_node_env="$tmp/invalid-redis-cluster-node.env"
write_env "$invalid_redis_cluster_node_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SPRING_DATA_REDIS_CLUSTER_NODES=redis-a.example.com" >>"$invalid_redis_cluster_node_env"
expect_fail "$invalid_redis_cluster_node_env" "SPRING_DATA_REDIS_CLUSTER_NODES entries must use host:port"

invalid_redis_cluster_port_env="$tmp/invalid-redis-cluster-port.env"
write_env "$invalid_redis_cluster_port_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SPRING_DATA_REDIS_CLUSTER_NODES=redis-a.example.com:65536" >>"$invalid_redis_cluster_port_env"
expect_fail "$invalid_redis_cluster_port_env" "SPRING_DATA_REDIS_CLUSTER_NODES port must be between 1 and 65535"

invalid_redis_redirects_env="$tmp/invalid-redis-redirects.env"
write_env "$invalid_redis_redirects_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS=-1" >>"$invalid_redis_redirects_env"
expect_fail "$invalid_redis_redirects_env" "SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS must be a non-negative integer"

invalid_redis_database_env="$tmp/invalid-redis-database.env"
write_env "$invalid_redis_database_env" "release-download-secret-32-bytes-minimum"
cat >>"$invalid_redis_database_env" <<'EOF'
SPRING_DATA_REDIS_CLUSTER_NODES=redis-a.example.com:6379
SPRING_DATA_REDIS_DATABASE=1
EOF
expect_fail "$invalid_redis_database_env" "SPRING_DATA_REDIS_DATABASE must be 0 when SPRING_DATA_REDIS_CLUSTER_NODES is set"

valid_redis_sentinel_env="$tmp/valid-redis-sentinel.env"
write_env "$valid_redis_sentinel_env" "release-download-secret-32-bytes-minimum"
cat >>"$valid_redis_sentinel_env" <<'EOF'
SPRING_DATA_REDIS_SENTINEL_MASTER=mymaster
SPRING_DATA_REDIS_SENTINEL_NODES=sentinel-a.example.com:26379,sentinel-b.example.com:26379
SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST=false
EOF
"$SCRIPT" "$valid_redis_sentinel_env" >/dev/null

missing_redis_sentinel_nodes_env="$tmp/missing-redis-sentinel-nodes.env"
write_env "$missing_redis_sentinel_nodes_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SPRING_DATA_REDIS_SENTINEL_MASTER=mymaster" >>"$missing_redis_sentinel_nodes_env"
expect_fail "$missing_redis_sentinel_nodes_env" "SPRING_DATA_REDIS_SENTINEL_NODES is required when SPRING_DATA_REDIS_SENTINEL_MASTER is set"

missing_redis_sentinel_master_env="$tmp/missing-redis-sentinel-master.env"
write_env "$missing_redis_sentinel_master_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SPRING_DATA_REDIS_SENTINEL_NODES=sentinel-a.example.com:26379" >>"$missing_redis_sentinel_master_env"
expect_fail "$missing_redis_sentinel_master_env" "SPRING_DATA_REDIS_SENTINEL_MASTER is required when SPRING_DATA_REDIS_SENTINEL_NODES is set"

invalid_redis_sentinel_port_env="$tmp/invalid-redis-sentinel-port.env"
write_env "$invalid_redis_sentinel_port_env" "release-download-secret-32-bytes-minimum"
cat >>"$invalid_redis_sentinel_port_env" <<'EOF'
SPRING_DATA_REDIS_SENTINEL_MASTER=mymaster
SPRING_DATA_REDIS_SENTINEL_NODES=sentinel-a.example.com:70000
EOF
expect_fail "$invalid_redis_sentinel_port_env" "SPRING_DATA_REDIS_SENTINEL_NODES port must be between 1 and 65535"

invalid_redis_sentinel_check_env="$tmp/invalid-redis-sentinel-check.env"
write_env "$invalid_redis_sentinel_check_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' "SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST=yes" >>"$invalid_redis_sentinel_check_env"
expect_fail "$invalid_redis_sentinel_check_env" "SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST must be true or false"

# An OAuth client id without its secret (or vice versa) leaves the provider half-configured:
# the login button renders but the exchange fails. Checked for every supported provider.
for provider in GITHUB GITLAB FEISHU DINGTALK; do
  missing_oauth_secret_env="$tmp/missing-oauth-secret.env"
  write_env "$missing_oauth_secret_env" "release-download-secret-32-bytes-minimum"
  printf 'OAUTH2_%s_CLIENT_ID=real-client-id\n' "$provider" >>"$missing_oauth_secret_env"
  expect_fail "$missing_oauth_secret_env" "OAUTH2_${provider}_CLIENT_SECRET is required"

  missing_oauth_id_env="$tmp/missing-oauth-id.env"
  write_env "$missing_oauth_id_env" "release-download-secret-32-bytes-minimum"
  printf 'OAUTH2_%s_CLIENT_SECRET=real-client-secret\n' "$provider" >>"$missing_oauth_id_env"
  expect_fail "$missing_oauth_id_env" "OAUTH2_${provider}_CLIENT_ID is required"
done

# A fully configured provider pair must pass.
valid_oauth_env="$tmp/valid-oauth.env"
write_env "$valid_oauth_env" "release-download-secret-32-bytes-minimum"
cat >>"$valid_oauth_env" <<'EOF'
OAUTH2_FEISHU_CLIENT_ID=cli_release_example
OAUTH2_FEISHU_CLIENT_SECRET=release-feishu-secret
EOF
"$SCRIPT" "$valid_oauth_env" >/dev/null

gateway_env="$tmp/gateway.env"
write_env "$gateway_env" "release-download-secret-32-bytes-minimum"
cat >>"$gateway_env" <<'EOF'
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED=true
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-id
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ALLOWED_ORGANIZATIONS=acme
SKILLHUB_AUTH_ENTERPRISE_GATEWAY_APPROVED_ENDPOINTS=https://gateway.example.com/login
EOF
"$SCRIPT" "$gateway_env" >/dev/null
grep -v '^SESSION_COOKIE_SECURE=' "$gateway_env" >"$tmp/gateway-missing-cookie.env"
expect_fail "$tmp/gateway-missing-cookie.env" 'SESSION_COOKIE_SECURE must be true'
printf '%s\n' 'SKILLHUB_AUTH_ENTERPRISE_GATEWAY_APPROVED_ENDPOINTS=https://gateway.example.com/login?app=acme' >>"$gateway_env"
expect_fail "$gateway_env" 'APPROVED_ENDPOINTS requires exact HTTPS login URLs'

saml_env="$tmp/saml.env"
write_env "$saml_env" "release-download-secret-32-bytes-minimum"
cat >>"$saml_env" <<'EOF'
SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED=true
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-id
SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS=acme
SKILLHUB_AUTH_ENTERPRISE_SAML_APPROVED_ENDPOINTS=https://idp.example.com/saml?app=acme
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID=fixture
EOF
printf 'SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=fixture:%s\n' "$(head -c 32 /dev/zero | base64)" >>"$saml_env"
"$SCRIPT" "$saml_env" >/dev/null
grep -v '^SESSION_COOKIE_SECURE=' "$saml_env" >"$tmp/saml-missing-cookie.env"
expect_fail "$tmp/saml-missing-cookie.env" 'SESSION_COOKIE_SECURE must be true'
cp "$saml_env" "$tmp/saml-root-api.env"
printf '%s\n' 'SKILLHUB_WEB_API_BASE_URL=/skillhub' >>"$tmp/saml-root-api.env"
expect_fail "$tmp/saml-root-api.env" 'organization SAML requires SKILLHUB_WEB_API_BASE_URL'
cp "$saml_env" "$tmp/saml-fixed-base.env"
printf '%s\n' 'SKILLHUB_PUBLIC_BASE_URL=https://skillhub.example.com/skillhub' 'SKILLHUB_WEB_BASE_PATH=' >>"$tmp/saml-fixed-base.env"
"$SCRIPT" "$tmp/saml-fixed-base.env" >/dev/null
for api_base in /skillhub https://skillhub.example.com/skillhub; do
  cp "$tmp/saml-fixed-base.env" "$tmp/saml-api-base.env"
  printf '%s\n' 'SKILLHUB_WEB_BASE_PATH=/skillhub/' "SKILLHUB_WEB_API_BASE_URL=$api_base" >>"$tmp/saml-api-base.env"
  "$SCRIPT" "$tmp/saml-api-base.env" >/dev/null
done
for api_base in /other https://skillhub.example.com/other https://api.example.com/skillhub https://skillhub.example.com:8443/skillhub; do
  cp "$tmp/saml-fixed-base.env" "$tmp/saml-api-mismatch.env"
  printf 'SKILLHUB_WEB_API_BASE_URL=%s\n' "$api_base" >>"$tmp/saml-api-mismatch.env"
  expect_fail "$tmp/saml-api-mismatch.env" 'organization SAML requires SKILLHUB_WEB_API_BASE_URL'
done
cp "$tmp/saml-fixed-base.env" "$tmp/saml-disabled-api.env"
printf '%s\n' 'SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED=false' 'SKILLHUB_WEB_BASE_PATH=/skillhub/' \
  'SKILLHUB_WEB_API_BASE_URL=https://api.example.com/skillhub' >>"$tmp/saml-disabled-api.env"
"$SCRIPT" "$tmp/saml-disabled-api.env" >/dev/null
printf '%s\n' 'SKILLHUB_WEB_BASE_PATH=/' >>"$tmp/saml-fixed-base.env"
expect_fail "$tmp/saml-fixed-base.env" 'SKILLHUB_WEB_BASE_PATH must match'
for setting in \
  SESSION_COOKIE_SECURE=false \
  SKILLHUB_AUTH_ENTERPRISE_SAML_APPROVED_ENDPOINTS=http://idp.example.com/saml \
  SKILLHUB_AUTH_ENTERPRISE_SAML_APPROVED_ENDPOINTS=https://user@idp.example.com/saml \
  SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS= \
  SKILLHUB_AUTH_ENTERPRISE_SAML_PUBLIC_BASE_URL=https://skillhub.example.com/wrong-prefix \
  SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=fixture:too-short; do
  cp "$saml_env" "$tmp/bad-saml.env"
  printf '%s\n' "$setting" >>"$tmp/bad-saml.env"
  expect_fail "$tmp/bad-saml.env" "${setting%%=*}"
done

oidc_env="$tmp/oidc.env"
write_env "$oidc_env" "release-download-secret-32-bytes-minimum"
cat >>"$oidc_env" <<'EOF'
SKILLHUB_ENTERPRISE_OIDC_ENABLED=true
SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true
SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED=true
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-id
SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=https://skillhub.example.com
SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST=idp.private.example
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID=oidc
EOF
printf 'SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=oidc:%s\n' "$(head -c 32 /dev/zero | base64)" >>"$oidc_env"
"$SCRIPT" "$oidc_env" >/dev/null

for setting in \
  SKILLHUB_ENTERPRISE_OIDC_ENABLED=maybe \
  SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=maybe \
  SKILLHUB_ENTERPRISE_DINGTALK_LOGIN_ENABLED=maybe \
  SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED=maybe \
  SKILLHUB_IDENTITY_DIRECTORY_PULL_SCHEDULING_ENABLED=maybe \
  SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED=maybe \
  SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=https://other.example.com \
  SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=http://skillhub.example.com \
  SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=https://skillhub.example.com/ \
  SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST=idp.* \
  SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=oidc:too-short; do
  cp "$oidc_env" "$tmp/bad-oidc.env"
  printf '%s\n' "$setting" >>"$tmp/bad-oidc.env"
  expect_fail "$tmp/bad-oidc.env" "${setting%%=*}"
done

for mode in '' LEGACY SHADOW; do
  cp "$oidc_env" "$tmp/inactive-oidc.env"
  printf 'SKILLHUB_IDENTITY_CORE_MODE=%s\n' "$mode" >>"$tmp/inactive-oidc.env"
  expect_fail "$tmp/inactive-oidc.env" 'SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE'
done
for allowlist in SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST; do
  for value in '' '   ' ', ,' ',acme' 'acme, ,north' 'acme,'; do
    cp "$oidc_env" "$tmp/unlisted-oidc.env"
    printf '%s=%s\n' "$allowlist" "$value" >>"$tmp/unlisted-oidc.env"
    expect_fail "$tmp/unlisted-oidc.env" "$allowlist is required"
  done
done

missing_oidc_callback_env="$tmp/missing-oidc-callback.env"
cp "$oidc_env" "$missing_oidc_callback_env"
printf '%s\n' 'SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=' >>"$missing_oidc_callback_env"
expect_fail "$missing_oidc_callback_env" 'SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI is required'

self_link_without_login_env="$tmp/self-link-without-login.env"
cp "$oidc_env" "$self_link_without_login_env"
printf '%s\n' 'SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=false' >>"$self_link_without_login_env"
expect_fail "$self_link_without_login_env" 'SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED requires'

for provider in DINGTALK WECOM; do
  app_env="$tmp/$provider.env"
  cp "$self_link_without_login_env" "$app_env"
  printf 'SKILLHUB_ENTERPRISE_%s_LOGIN_ENABLED=true\n' "$provider" >>"$app_env"
  "$SCRIPT" "$app_env" >/dev/null
  printf '%s\n' 'SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=' >>"$app_env"
  expect_fail "$app_env" 'SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI is required'
  printf '%s\n' 'SKILLHUB_ENTERPRISE_OIDC_ENABLED=false' >>"$app_env"
  expect_fail "$app_env" 'requires SKILLHUB_ENTERPRISE_OIDC_ENABLED=true'
done

# Compose must pass OIDC switches to Server and the derived Web login entry.
oidc_compose_env="$tmp/oidc-compose.env"
cp "$oidc_env" "$oidc_compose_env"
env -u SKILLHUB_ENTERPRISE_OIDC_ENABLED \
    -u SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED \
    -u SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED \
    -u SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI \
    -u SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST \
    docker compose --env-file "$oidc_compose_env" -f "$REPO_ROOT/compose.release.yml" config --format json \
  >"$tmp/compose-oidc.json"
python3 - "$tmp/compose-oidc.json" <<'CHECK'
import json
import sys

with open(sys.argv[1], encoding="utf-8") as config:
    services = json.load(config)["services"]
server = services["server"]["environment"]
web = services["web"]["environment"]
assert server["SKILLHUB_ENTERPRISE_OIDC_ENABLED"] == "true"
assert server["SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED"] == "true"
assert server["SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED"] == "true"
assert server["SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI"] == "https://skillhub.example.com"
assert server["SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST"] == "idp.private.example"
assert web["SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED"] == "true"
CHECK

missing_cas_approval_env="$tmp/missing-cas-approval.env"
write_env "$missing_cas_approval_env" "release-download-secret-32-bytes-minimum"
cat >>"$missing_cas_approval_env" <<'EOF'
SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED=true
SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS=acme
EOF
expect_fail "$missing_cas_approval_env" "SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES is required"

ready_cas_env="$tmp/ready-cas.env"
cp "$missing_cas_approval_env" "$ready_cas_env"
cat >>"$ready_cas_env" <<'EOF'
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-id, north-id
SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS=acme, north
SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES=company-cas=https://sso.example.com/cas, secondary=https://[2001:db8::1]:8443/cas/app=skillhub, ipv4=https://192.0.2.1/cas, dual=https://[::ffff:192.0.2.1]/cas
EOF
"$SCRIPT" "$ready_cas_env" >/dev/null

for mode in '' LEGACY SHADOW; do
  inactive_cas_env="$tmp/inactive-cas.env"
  cp "$ready_cas_env" "$inactive_cas_env"
  printf 'SKILLHUB_IDENTITY_CORE_MODE=%s\n' "$mode" >>"$inactive_cas_env"
  expect_fail "$inactive_cas_env" 'SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE'
done

unlisted_cas_env="$tmp/unlisted-cas.env"
for allowlist in SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS; do
  for value in '' '   ' ', ,' ',acme' 'acme, ,north' 'acme,'; do
    cp "$ready_cas_env" "$unlisted_cas_env"
    printf '%s=%s\n' "$allowlist" "$value" >>"$unlisted_cas_env"
    expect_fail "$unlisted_cas_env" "$allowlist is required"
  done
done

for entry in \
  'https://sso.example.com/cas' \
  'bad authority=https://sso.example.com' \
  'company-cas=http://sso.example.com' \
  'company-cas=https:///cas' \
  'company-cas=https://cas..example.org/cas' \
  'company-cas=https://cas.-example.org/cas' \
  'company-cas=https://cas.example-.org/cas' \
  'company-cas=https://cas.example.123/cas' \
  'company-cas=https://999.1.1.1/cas' \
  'company-cas=https://[:]/cas' \
  'company-cas=https://[2001:db8::1::2]/cas' \
  'company-cas=https://[:2001:db8::1]/cas' \
  'company-cas=https://[1:2:3:4:5:6:7:xyz]/cas' \
  'company-cas=https://[::ffff:999.0.2.1]/cas' \
  'company-cas=https://sso.example.com:65536/cas' \
  'company-cas=https://sso.example.com/cas/../other' \
  'company-cas=https://sso.example.com/cas?query' \
  'company-cas=https://sso.example.com/cas#fragment' \
  'company-cas=https://sso.example.com/cas,'; do
  malformed_cas_env="$tmp/malformed-cas.env"
  cp "$ready_cas_env" "$malformed_cas_env"
  printf 'SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES=%s\n' "$entry" >>"$malformed_cas_env"
  expect_fail "$malformed_cas_env" 'must contain comma-separated identity-domain=https://CAS-base entries'
done

printf '%s\n' 'SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES=company-cas=https://user:fixture-secret@sso.example.com' >>"$malformed_cas_env"
if diagnostic=$("$SCRIPT" "$malformed_cas_env" 2>&1); then
  fail 'CAS endpoint validation must reject credentials in an approved URL'
fi
[[ $diagnostic == *'must contain comma-separated identity-domain=https://CAS-base entries'* ]] \
  || fail 'expected an approved CAS endpoint validation error'
if [[ $diagnostic == *fixture-secret* ]]; then
  fail 'CAS endpoint validation must not print credentials from an invalid URL'
fi

insecure_cas_env="$tmp/insecure-cas.env"
cp "$ready_cas_env" "$insecure_cas_env"
printf '%s\n' 'SKILLHUB_PUBLIC_BASE_URL=http://skillhub.example.com' >>"$insecure_cas_env"
expect_fail "$insecure_cas_env" "SKILLHUB_PUBLIC_BASE_URL must use HTTPS when organization CAS is enabled"

draft_env="$tmp/draft.env"
while IFS= read -r line || [[ -n "$line" ]]; do
  case "$line" in
    SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=*)
      printf '%s\n' "SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET=release-download-secret-32-bytes-minimum"
      ;;
    *)
      printf '%s\n' "$line"
      ;;
  esac
done <"$REPO_ROOT/.env.release.draft" >"$draft_env"
expect_fail "$draft_env" "POSTGRES_PASSWORD"

invalid_chunked_env="$tmp/invalid-chunked.env"
write_env "$invalid_chunked_env" "release-download-secret-32-bytes-minimum"
printf '%s\n' 'SKILLHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING=perhaps' >>"$invalid_chunked_env"
expect_fail "$invalid_chunked_env" "SKILLHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING"

echo "validate-release-config-test passed"
