#!/bin/sh
set -eu

ENV_FILE="${1:-.env.release}"

if [ ! -f "$ENV_FILE" ]; then
  echo "ERROR: env file not found: $ENV_FILE" >&2
  exit 1
fi

while IFS= read -r raw_line || [ -n "$raw_line" ]; do
  line=$(printf '%s' "$raw_line" | tr -d '\r')
  case "$line" in
    ""|\#*) continue ;;
  esac
  export "$line"
done < "$ENV_FILE"

errors=0
warnings=0

error() {
  errors=$((errors + 1))
  echo "ERROR: $*" >&2
}

warn() {
  warnings=$((warnings + 1))
  echo "WARN: $*" >&2
}

require_non_empty() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    error "$var_name is required"
  fi
}

reject_values() {
  var_name="$1"
  shift
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  for bad in "$@"; do
    if [ "$var_value" = "$bad" ]; then
      error "$var_name still uses placeholder/default value: $bad"
      return 0
    fi
  done
}

reject_patterns() {
  var_name="$1"
  shift
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  for pattern in "$@"; do
    case "$var_value" in
      $pattern)
        error "$var_name still uses placeholder/default pattern: $var_value"
        return 0
        ;;
    esac
  done
}

validate_url() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    http://*|https://*) ;;
    *) error "$var_name must start with http:// or https://" ;;
  esac
  # A query or fragment corrupts these base URLs: they are string-concatenated
  # with paths (e.g. ${SKILLHUB_PUBLIC_BASE_URL}/cli/auth), so a trailing
  # ?query/#fragment would swallow the appended path.
  case "$var_value" in
    *'?'*|*'#'*) error "$var_name must not contain a query ('?') or fragment ('#')" ;;
  esac
  # Reject a scheme with no host (e.g. https://), which would concatenate into an
  # invalid URL such as https:///cli/auth.
  case "$var_value" in
    http://*|https://*)
      rest=${var_value#*://}
      host=${rest%%[/?#]*}
      if [ -z "$host" ]; then
        error "$var_name must include a host (e.g. https://skills.example.com): $var_value"
      fi
      ;;
  esac
}

require_organization_list() {
  var_name=$1
  eval "remaining=\${$var_name:-}"
  while :; do
    case "${remaining%%,*}" in
      *[![:space:]]*) ;;
      *) error "$var_name is required and must be a comma-separated list without blank entries"; return ;;
    esac
    case "$remaining" in
      *,*) remaining=${remaining#*,} ;;
      *) return ;;
    esac
  done
}

validate_cas_approved_endpoints() {
  entries=${SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES:-}
  [ -z "$entries" ] && return 0
  if ! printf '%s\n' "$entries" | LC_ALL=C awk -F, '
    function valid_ipv4(host, octets, count, j) {
      count = split(host, octets, /[.]/)
      if (count != 4) return 0
      for (j = 1; j <= count; j++) {
        if (octets[j] !~ /^[0-9]+$/ || length(octets[j]) > 3 || octets[j] + 0 > 255) return 0
      }
      return 1
    }

    function valid_ipv6(host, groups, count, compressed, j) {
      if (host !~ /:/ || host ~ /:::/ || host ~ /::.*::/ || host ~ /^:[^:]|[^:]:$/) return 0
      if (host ~ /[.]/) {
        if (!match(host, /[0-9.]+$/) || substr(host, RSTART - 1, 1) != ":" || !valid_ipv4(substr(host, RSTART))) return 0
        sub(/[0-9.]+$/, "0:0", host)
      }
      compressed = sub(/::/, ":", host)
      if (compressed) {
        sub(/^:/, "", host)
        sub(/:$/, "", host)
      }
      count = split(host, groups, /:/)
      for (j = 1; j <= count; j++) {
        if (groups[j] !~ /^[0-9A-Fa-f]+$/ || length(groups[j]) > 4) return 0
      }
      return compressed ? count < 8 : count == 8
    }

    function valid_host(host, labels, count, j) {
      if (length(host) > 253) return 0
      if (host ~ /^\[/) return valid_ipv6(substr(host, 2, length(host) - 2))
      count = split(host, labels, /[.]/)
      if (count > 1 && labels[count] ~ /^[0-9]/) return valid_ipv4(host)
      for (j = 1; j <= count; j++) {
        if (labels[j] !~ /^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?$/) return 0
      }
      return 1
    }

    NR != 1 { exit 1 }
    {
      for (i = 1; i <= NF; i++) {
        entry = $i
        sub(/^[[:blank:]]+/, "", entry)
        sub(/[[:blank:]]+$/, "", entry)
        if (entry !~ /^[A-Za-z0-9][A-Za-z0-9._-]*=[Hh][Tt][Tt][Pp][Ss]:\/\/(\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?)(:[0-9]+)?(\/[A-Za-z0-9._~+=-]+)*\/?$/) exit 1
        if (index(entry, "=") > 129 || length(entry) - index(entry, "=") > 512) exit 1
        url = substr(entry, index(entry, "=") + 9)
        if (url ~ /\/[.][.]?(\/|$)/) exit 1
        host = url
        sub(/\/.*/, "", host)
        if (match(host, /:[0-9]+$/)) {
          port = substr(host, RSTART + 1)
          if (port ~ /^0/ || port + 0 > 65535) exit 1
          host = substr(host, 1, RSTART - 1)
        }
        if (!valid_host(host)) exit 1
      }
    }
  '; then
    error "SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES must contain comma-separated identity-domain=https://CAS-base entries"
  fi
}

validate_device_auth_verification_uri() {
  device_uri=${DEVICE_AUTH_VERIFICATION_URI:-}
  # Unlike a base URL, this is a complete destination. Blank means derive it
  # in the backend; custom destinations may include query/fragment components.
  if [ -z "$(printf '%s' "$device_uri" | tr -d '[:space:]')" ]; then
    return 0
  fi
  case "$device_uri" in
    *[[:space:]]*|*'\'*)
      error "DEVICE_AUTH_VERIFICATION_URI must be a valid HTTP(S) URL or root-relative path"
      return 0
      ;;
    //*)
      error "DEVICE_AUTH_VERIFICATION_URI must not be a scheme-relative URL"
      return 0
      ;;
    /*) return 0 ;;
  esac
  case "$device_uri" in
    [hH][tT][tT][pP]://*|[hH][tT][tT][pP][sS]://*)
      device_authority=${device_uri#*://}
      device_authority=${device_authority%%[/?#]*}
      case "$device_authority" in
        ""|:*|*@*)
          error "DEVICE_AUTH_VERIFICATION_URI must include a host without credentials"
          ;;
      esac
      ;;
    *) error "DEVICE_AUTH_VERIFICATION_URI must be an HTTP(S) URL or root-relative path" ;;
  esac
}

validate_web_api_base_url() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    http://*|https://*) ;;
    //*) error "$var_name must be an absolute http(s) URL or a root-relative path" ;;
    /*) ;;
    *) error "$var_name must be an absolute http(s) URL or a root-relative path" ;;
  esac
}

validate_no_trailing_slash() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    */) error "$var_name must not have a trailing slash" ;;
  esac
}

validate_web_base_path_format() {
  # Mirror the runtime check in web/docker-entrypoint.d/20-base-path.sh so invalid
  # values are rejected here instead of only failing at container start.
  value="${SKILLHUB_WEB_BASE_PATH:-}"
  [ -z "$value" ] && return 0
  case "$value" in
    /|/*/) ;;
    *) error "SKILLHUB_WEB_BASE_PATH must be '/' or start and end with '/': $value"; return ;;
  esac
  case "$value" in
    *//*|*[!A-Za-z0-9._~/-]*) error "SKILLHUB_WEB_BASE_PATH contains unsupported characters: $value"; return ;;
  esac
  case "$value" in
    */./*|*/../*) error "SKILLHUB_WEB_BASE_PATH must not contain '.' or '..' path segments: $value" ;;
  esac
  if [ "$value" != / ]; then
    first_segment=${value#/}
    first_segment=${first_segment%%/*}
    case "$first_segment" in
      api|oauth2|login|assets|registry|nginx-health|.well-known|runtime-config.js|_skillhub-analytics)
        error "SKILLHUB_WEB_BASE_PATH must not start with a segment reserved by the SkillHub server ($first_segment); it would shadow the server's own Nginx location: $value"
        ;;
    esac
  fi
}

validate_api_base_path_alignment() {
  web_base_path="${SKILLHUB_WEB_BASE_PATH:-/}"
  api_base="${SKILLHUB_WEB_API_BASE_URL:-}"
  if [ "$web_base_path" = / ] || [ -z "$api_base" ]; then
    return 0
  fi
  # An absolute API URL points at a separate host and is allowed to differ.
  case "$api_base" in
    http://* | https://*) return 0 ;;
  esac
  expected="${web_base_path%/}"
  if [ "$api_base" != "$expected" ]; then
    error "SKILLHUB_WEB_API_BASE_URL ($api_base) must equal SKILLHUB_WEB_BASE_PATH without its trailing slash ($expected) for same-origin sub-path routing, or be an absolute URL for a separate API host"
  fi
}

validate_public_base_path_alignment() {
  web_base_path="${SKILLHUB_WEB_BASE_PATH:-/}"
  public_base_url="${SKILLHUB_PUBLIC_BASE_URL:-}"
  if [ "$web_base_path" = / ] || [ -z "$public_base_url" ]; then
    return 0
  fi

  # Compare the URL path component exactly, not just the suffix: https://host/other/skillhub
  # ends with /skillhub but serves the app at /other/skillhub, which would not match.
  rest="${public_base_url#*://}"
  case "$rest" in
    */*) public_path="/${rest#*/}" ;;
    *) public_path="" ;;
  esac
  public_path="${public_path%/}"
  required="${web_base_path%/}"
  if [ "$public_path" != "$required" ]; then
    error "SKILLHUB_PUBLIC_BASE_URL path ($public_path) must equal SKILLHUB_WEB_BASE_PATH without its trailing slash ($required)"
  fi
}

validate_boolean() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    ""|true|false) ;;
    *) error "$var_name must be true or false" ;;
  esac
}

validate_port() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  case "$var_value" in
    *[!0-9]*|"") error "$var_name must be numeric" ;;
    *)
      if [ "$var_value" -lt 1 ] || [ "$var_value" -gt 65535 ]; then
        error "$var_name must be between 1 and 65535"
      fi
      ;;
  esac
}

validate_min_length() {
  var_name="$1"
  min_length="$2"
  eval "var_value=\${$var_name:-}"
  if [ -z "$var_value" ]; then
    return 0
  fi
  if [ "${#var_value}" -lt "$min_length" ]; then
    error "$var_name must be at least $min_length characters"
  fi
}

validate_non_negative_integer() {
  var_name="$1"
  eval "var_value=\${$var_name:-}"
  case "$var_value" in
    "") ;;
    *[!0-9]*) error "$var_name must be a non-negative integer" ;;
  esac
}

validate_redis_nodes() {
  var_name="$1"
  eval "nodes=\${$var_name:-}"
  if [ -z "$nodes" ]; then
    return 0
  fi

  old_ifs="$IFS"
  IFS=","
  for node in $nodes; do
    host=${node%:*}
    port=${node##*:}
    if [ -z "$host" ] || [ "$host" = "$node" ]; then
      error "$var_name entries must use host:port"
      continue
    fi
    case "$host" in
      *[!A-Za-z0-9._-]*)
        error "$var_name contains an invalid host: $host"
        ;;
    esac
    case "$port" in
      *[!0-9]*|"")
        error "$var_name contains an invalid port: $node"
        ;;
      *)
        if [ "$port" -lt 1 ] || [ "$port" -gt 65535 ]; then
          error "$var_name port must be between 1 and 65535: $node"
        fi
        ;;
    esac
  done
  IFS="$old_ifs"
}

validate_redis_sentinel_configuration() {
  master="${SPRING_DATA_REDIS_SENTINEL_MASTER:-}"
  nodes="${SPRING_DATA_REDIS_SENTINEL_NODES:-}"

  if [ -n "$master" ] && [ -z "$nodes" ]; then
    error "SPRING_DATA_REDIS_SENTINEL_NODES is required when SPRING_DATA_REDIS_SENTINEL_MASTER is set"
  fi
  if [ -n "$nodes" ] && [ -z "$master" ]; then
    error "SPRING_DATA_REDIS_SENTINEL_MASTER is required when SPRING_DATA_REDIS_SENTINEL_NODES is set"
  fi
  validate_redis_nodes SPRING_DATA_REDIS_SENTINEL_NODES
}

validate_redis_cluster_database() {
  if [ -z "${SPRING_DATA_REDIS_CLUSTER_NODES:-}" ]; then
    return 0
  fi

  case "${SPRING_DATA_REDIS_DATABASE:-0}" in
    0) ;;
    *) error "SPRING_DATA_REDIS_DATABASE must be 0 when SPRING_DATA_REDIS_CLUSTER_NODES is set" ;;
  esac
}

require_non_empty SKILLHUB_PUBLIC_BASE_URL
validate_url SKILLHUB_PUBLIC_BASE_URL
validate_no_trailing_slash SKILLHUB_PUBLIC_BASE_URL

require_non_empty SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET
reject_values SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET "change-me-in-production" "replace-me" "replace-with-random-download-secret-32-bytes"
reject_patterns SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET "TODO_*" "todo_*" "replace*"
validate_min_length SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET 32

reject_values POSTGRES_PASSWORD "change-this-postgres-password" "skillhub_demo" "skillhub_dev"
reject_patterns POSTGRES_PASSWORD "TODO_*" "todo_*"
reject_values BOOTSTRAP_ADMIN_PASSWORD "replace-this-admin-password" "ChangeMe!2026" "Admin@2026"
reject_patterns BOOTSTRAP_ADMIN_PASSWORD "TODO_*" "todo_*" "replace*"
if [ "${BOOTSTRAP_ADMIN_ENABLED:-false}" = "true" ]; then
  require_non_empty BOOTSTRAP_ADMIN_PASSWORD
fi
reject_values SKILLHUB_STORAGE_S3_ACCESS_KEY "replace-me"
reject_values SKILLHUB_STORAGE_S3_SECRET_KEY "replace-me"
reject_patterns SKILLHUB_STORAGE_S3_ACCESS_KEY "TODO_*" "todo_*" "replace*"
reject_patterns SKILLHUB_STORAGE_S3_SECRET_KEY "TODO_*" "todo_*" "replace*"
reject_patterns SPRING_MAIL_USERNAME "TODO_*" "todo_*" "replace*"
reject_patterns SPRING_MAIL_PASSWORD "TODO_*" "todo_*" "replace*"

validate_boolean SESSION_COOKIE_SECURE
validate_boolean BOOTSTRAP_ADMIN_ENABLED
validate_boolean SKILLHUB_TRUST_FORWARDED_PROTO
validate_boolean SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED
validate_boolean SKILLHUB_AUTH_ENTERPRISE_CAS_SELF_LINK_ENABLED
validate_boolean SKILLHUB_WEB_AUTH_ENTERPRISE_CAS_ENABLED
if [ "${SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED:-false}" = "true" ]; then
  case "${SKILLHUB_IDENTITY_CORE_MODE:-LEGACY}" in
    [Aa][Cc][Tt][Ii][Vv][Ee]) ;;
    *) error "SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE when organization CAS is enabled" ;;
  esac
  require_organization_list SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST
  require_organization_list SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS
  require_non_empty SKILLHUB_AUTH_ENTERPRISE_CAS_APPROVED_ENDPOINT_ENTRIES
  validate_cas_approved_endpoints
  case "${SKILLHUB_PUBLIC_BASE_URL:-}" in
    https://*) ;;
    *) error "SKILLHUB_PUBLIC_BASE_URL must use HTTPS when organization CAS is enabled" ;;
  esac
fi
validate_boolean SKILLHUB_ENTERPRISE_OIDC_ENABLED
validate_boolean SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED
validate_boolean SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED
validate_boolean SKILLHUB_ENTERPRISE_DINGTALK_LOGIN_ENABLED
validate_boolean SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED
validate_boolean SKILLHUB_IDENTITY_DIRECTORY_PULL_SCHEDULING_ENABLED
validate_boolean SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED
if ! python3 - <<'PY'
import base64
import os
import re

env = os.environ

def truthy(value):
    return value.strip().lower() in ('true', '1', 'yes')

apps = any(truthy(env.get(name, '')) for name in (
    'SKILLHUB_ENTERPRISE_DINGTALK_LOGIN_ENABLED', 'SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED',
))
if apps and not truthy(env.get('SKILLHUB_ENTERPRISE_OIDC_ENABLED', '')):
    raise SystemExit('DingTalk / WeCom login requires SKILLHUB_ENTERPRISE_OIDC_ENABLED=true')

enabled = any(truthy(env.get(name, '')) for name in (
    'SKILLHUB_ENTERPRISE_OIDC_ENABLED',
    'SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED',
    'SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED',
))
if not enabled:
    raise SystemExit

if env.get('SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED', '').strip().lower() in ('true', '1', 'yes') \
        and not apps and not truthy(env.get('SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED', '')):
    raise SystemExit('SKILLHUB_ENTERPRISE_OIDC_SELF_LINK_ENABLED requires SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED=true or an enabled enterprise app')

if env.get('SKILLHUB_IDENTITY_CORE_MODE', '').strip().upper() != 'ACTIVE':
    raise SystemExit('SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE when organization OIDC / Feishu login is enabled')

allowlist = env.get('SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST', '')
if not allowlist.strip() or any(not item.strip() for item in allowlist.split(',')):
    raise SystemExit('SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST is required and must be a comma-separated list without blank entries')

public = env.get('SKILLHUB_PUBLIC_BASE_URL', '')
callback = env.get('SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI', '')
if apps or truthy(env.get('SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED', '')):
    if not public.startswith('https://') or public.endswith('/') or '?' in public or '#' in public:
        raise SystemExit('SKILLHUB_PUBLIC_BASE_URL must be an external HTTPS base without a trailing slash or query/fragment when organization OIDC login is enabled')
    if not callback:
        raise SystemExit('SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI is required when organization OIDC login is enabled')
    if callback != public:
        raise SystemExit('SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI must equal SKILLHUB_PUBLIC_BASE_URL')

host_allowlist = env.get('SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST', '')
if host_allowlist.strip():
    for host in host_allowlist.split(','):
        host = host.strip()
        if not host or not re.fullmatch(r'[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?', host):
            raise SystemExit('SKILLHUB_ENTERPRISE_OIDC_PRIVATE_HOST_ALLOWLIST must contain exact private IdP host names without wildcards')

key_ids = set()
try:
    for item in env.get('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS', '').split(','):
        key_id, encoded = item.strip().split(':', 1)
        if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{2,127}', key_id) or key_id in key_ids:
            raise SystemExit('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS must contain distinct key IDs')
        if len(base64.b64decode(encoded + '=' * (-len(encoded) % 4), validate=True)) != 32:
            raise SystemExit('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS values must be Base64-encoded 32-byte keys')
        key_ids.add(key_id)
except ValueError:
    raise SystemExit('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS values must be Base64-encoded 32-byte keys')
if env.get('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID', '').strip() not in key_ids:
    raise SystemExit('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID must match a key in SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS')
PY
then
  error "organization OIDC / Feishu configuration is invalid (preflight requires python3)"
fi
validate_boolean SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED
validate_boolean SKILLHUB_WEB_AUTH_ENTERPRISE_GATEWAY_ENABLED
if [ "${SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED:-false}" = true ]; then
  if [ "${SESSION_COOKIE_SECURE:-false}" != true ]; then
    error "SESSION_COOKIE_SECURE must be true when organization GATEWAY is enabled"
  fi
  case "${SKILLHUB_IDENTITY_CORE_MODE:-}" in
    [Aa][Cc][Tt][Ii][Vv][Ee]) ;;
    *) error "SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE when organization GATEWAY is enabled" ;;
  esac
  require_organization_list SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ALLOWED_ORGANIZATIONS
  require_organization_list SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST
fi
validate_boolean SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED
validate_boolean SKILLHUB_WEB_AUTH_ENTERPRISE_SAML_ENABLED
if [ "${SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED:-false}" = true ]; then
  if [ "${SESSION_COOKIE_SECURE:-false}" != true ]; then
    error "SESSION_COOKIE_SECURE must be true when organization SAML is enabled"
  fi
  case "${SKILLHUB_IDENTITY_CORE_MODE:-}" in
    [Aa][Cc][Tt][Ii][Vv][Ee]) ;;
    *) error "SKILLHUB_IDENTITY_CORE_MODE must be ACTIVE when organization SAML is enabled" ;;
  esac
  require_organization_list SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS
  require_organization_list SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST
fi
if [ "${SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED:-false}" = true ] || [ "${SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED:-false}" = true ]; then
  if ! python3 - <<'PY'
import base64
import os
import re
from urllib.parse import urlsplit

env = os.environ
saml = env.get('SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED') == 'true'
gateway = env.get('SKILLHUB_AUTH_ENTERPRISE_GATEWAY_ENABLED') == 'true'

def https_url(value):
    try:
        parsed = urlsplit(value)
        return (len(value) <= 2048 and value.startswith('https://') and parsed.hostname
                and re.fullmatch(r'(?:\[[0-9A-Fa-f:.]+\]|[A-Za-z0-9.-]+)(?::[0-9]+)?', parsed.netloc)
                and (parsed.port is None or parsed.port > 0)
                and not re.search(r'[\x00-\x20\x60\x7f,#<>"{}|^\\]|%(?![0-9a-fA-F]{2})', value))
    except ValueError:
        return False

public = env.get('SKILLHUB_PUBLIC_BASE_URL', '')
if gateway:
    prefix = 'SKILLHUB_AUTH_ENTERPRISE_GATEWAY_'
    if env.get(prefix + 'PUBLIC_BASE_URL') and env[prefix + 'PUBLIC_BASE_URL'] != public:
        raise SystemExit(prefix + 'PUBLIC_BASE_URL must match the public HTTPS base including its subpath')
    for endpoint in env.get(prefix + 'APPROVED_ENDPOINTS', '').split(','):
        endpoint = endpoint.strip()
        if (not https_url(endpoint) or '?' in endpoint or len(endpoint) > 1024
                or not re.fullmatch(r'(/[A-Za-z0-9_~.-]+)*/?', urlsplit(endpoint).path)
                or any(part in {'.', '..'} for part in urlsplit(endpoint).path.split('/'))):
            raise SystemExit(prefix + 'APPROVED_ENDPOINTS requires exact HTTPS login URLs without queries or fragments')
protocol = 'SAML' if saml else 'GATEWAY'
prefix = 'SKILLHUB_AUTH_ENTERPRISE_' + protocol + '_'
base = env.get(prefix + 'PUBLIC_BASE_URL') or public
if (not https_url(base) or '?' in base or base != public
        or not re.fullmatch(r'(/[A-Za-z0-9_~.-]+)*', urlsplit(base).path)
        or any(part in {'.', '..'} for part in urlsplit(base).path.split('/'))):
    raise SystemExit(prefix + 'PUBLIC_BASE_URL must match the public HTTPS base including its subpath')
public_path = urlsplit(base).path
web_base = env.get('SKILLHUB_WEB_BASE_PATH', '')
if web_base and web_base.rstrip('/') != public_path:
    raise SystemExit(f'SKILLHUB_WEB_BASE_PATH must match the public HTTPS base path when organization {protocol} is enabled')
api_base = env.get('SKILLHUB_WEB_API_BASE_URL', '')
if api_base not in ('', public_path, base):
    raise SystemExit(f'organization {protocol} requires SKILLHUB_WEB_API_BASE_URL to be empty, the public HTTPS base path, or the exact public HTTPS base')
if not saml:
    raise SystemExit(0)
if not all(https_url(url.strip()) for url in env.get(prefix + 'APPROVED_ENDPOINTS', '').split(',')):
    raise SystemExit(prefix + 'APPROVED_ENDPOINTS requires exact HTTPS SSO URLs without credentials or fragments')

key_ids = set()
try:
    for item in env.get('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS', '').split(','):
        key_id, encoded = item.strip().split(':', 1)
        if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{2,127}', key_id) or key_id in key_ids:
            raise ValueError
        if len(base64.b64decode(encoded + '=' * (-len(encoded) % 4), validate=True)) != 32:
            raise ValueError
        key_ids.add(key_id)
    if env.get('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID', '').strip() not in key_ids:
        raise ValueError
except ValueError:
    raise SystemExit('SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS must contain distinct 32-byte keys including the active key ID')
PY
  then
    error "organization SAML or gateway configuration is invalid (preflight requires python3)"
  fi
fi
validate_boolean SKILLHUB_BUILTIN_SKILLS_ENABLED
validate_boolean SKILLHUB_HANDOVER_ENABLED
validate_boolean SKILLHUB_OWNERSHIP_CONVERSION_ENABLED
validate_boolean SKILLHUB_IDENTITY_DIRECTORY_ENABLED
validate_boolean SKILLHUB_IDENTITY_DIRECTORY_GROUPS_ENABLED
validate_boolean SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ENABLED
if [ "${SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ENABLED:-false}" = "true" ]; then
  require_non_empty SKILLHUB_IDENTITY_FEISHU_DIRECTORY_ORGANIZATION_ID
  require_non_empty SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_ID
  require_non_empty SKILLHUB_IDENTITY_FEISHU_DIRECTORY_APP_SECRET
fi

validate_boolean SKILLHUB_BUSINESS_LOGS_ENABLED
case "${SKILLHUB_ACTUATOR_EXPOSURE_INCLUDE:-health,info}" in
  health,info|health,info,metrics,prometheus) ;;
  *) error "SKILLHUB_ACTUATOR_EXPOSURE_INCLUDE must be health,info or health,info,metrics,prometheus" ;;
esac
# Do not echo the endpoint or authentication headers. Full URL/budget validation is at startup.
if [ "${SKILLHUB_BUSINESS_LOGS_ENABLED:-false}" = "true" ]; then
  require_non_empty SKILLHUB_BUSINESS_LOGS_ENDPOINT
  case "${SKILLHUB_BUSINESS_LOGS_ENDPOINT:-}" in
    http://*|https://*) ;;
    *) error "SKILLHUB_BUSINESS_LOGS_ENDPOINT requires an HTTP(S) Logs URL" ;;
  esac
  case "${SKILLHUB_BUSINESS_LOGS_ENDPOINT:-}" in
    *'@'*|*'?'*|*'#'*) error "SKILLHUB_BUSINESS_LOGS_ENDPOINT must not contain credentials, query or fragment" ;;
  esac
fi
validate_boolean SKILLHUB_STORAGE_S3_DISABLE_CHUNKED_ENCODING
validate_boolean SKILLHUB_STORAGE_S3_FORCE_PATH_STYLE
validate_boolean SKILLHUB_STORAGE_S3_AUTO_CREATE_BUCKET
validate_boolean SPRING_DATA_REDIS_SSL_ENABLED
validate_boolean SKILLHUB_REDIS_SENTINEL_CHECK_SENTINELS_LIST

validate_port POSTGRES_PORT
validate_port REDIS_PORT
validate_port API_PORT
validate_port WEB_PORT
validate_non_negative_integer SPRING_DATA_REDIS_CLUSTER_MAX_REDIRECTS
validate_redis_nodes SPRING_DATA_REDIS_CLUSTER_NODES
validate_redis_cluster_database
validate_redis_sentinel_configuration

require_non_empty POSTGRES_DB
require_non_empty POSTGRES_USER
require_non_empty POSTGRES_PASSWORD

storage_provider="${SKILLHUB_STORAGE_PROVIDER:-}"
case "$storage_provider" in
  s3)
    require_non_empty SKILLHUB_STORAGE_S3_ENDPOINT
    require_non_empty SKILLHUB_STORAGE_S3_BUCKET
    if [ -n "${SKILLHUB_STORAGE_S3_ACCESS_KEY:-}" ] && [ -z "${SKILLHUB_STORAGE_S3_SECRET_KEY:-}" ]; then
      error "SKILLHUB_STORAGE_S3_SECRET_KEY is required when SKILLHUB_STORAGE_S3_ACCESS_KEY is set"
    fi
    if [ -z "${SKILLHUB_STORAGE_S3_ACCESS_KEY:-}" ] && [ -n "${SKILLHUB_STORAGE_S3_SECRET_KEY:-}" ]; then
      error "SKILLHUB_STORAGE_S3_ACCESS_KEY is required when SKILLHUB_STORAGE_S3_SECRET_KEY is set"
    fi
    require_non_empty SKILLHUB_STORAGE_S3_REGION
    validate_url SKILLHUB_STORAGE_S3_ENDPOINT
    validate_url SKILLHUB_STORAGE_S3_PUBLIC_ENDPOINT
    ;;
  local)
    warn "SKILLHUB_STORAGE_PROVIDER=local is only suitable for non-production or temporary validation"
    ;;
  "")
    error "SKILLHUB_STORAGE_PROVIDER is required"
    ;;
  *)
    error "SKILLHUB_STORAGE_PROVIDER must be either local or s3"
    ;;
esac

if [ -n "${SKILLHUB_WEB_API_BASE_URL:-}" ]; then
  validate_web_api_base_url SKILLHUB_WEB_API_BASE_URL
  validate_no_trailing_slash SKILLHUB_WEB_API_BASE_URL
fi

validate_web_base_path_format
validate_public_base_path_alignment
validate_api_base_path_alignment

validate_device_auth_verification_uri

if [ "${SESSION_COOKIE_SECURE:-true}" != "true" ]; then
  warn "SESSION_COOKIE_SECURE is not true; only acceptable behind plain HTTP during temporary local verification"
fi

if [ "${POSTGRES_BIND_ADDRESS:-127.0.0.1}" != "127.0.0.1" ]; then
  warn "POSTGRES_BIND_ADDRESS is not 127.0.0.1; confirm database exposure is intended"
fi

if [ "${REDIS_BIND_ADDRESS:-127.0.0.1}" != "127.0.0.1" ]; then
  warn "REDIS_BIND_ADDRESS is not 127.0.0.1; confirm Redis exposure is intended"
fi

for provider in GITHUB GITLAB FEISHU DINGTALK; do
  eval "oauth_id=\"\${OAUTH2_${provider}_CLIENT_ID:-}\""
  eval "oauth_secret=\"\${OAUTH2_${provider}_CLIENT_SECRET:-}\""
  if [ -n "$oauth_id" ] && [ -z "$oauth_secret" ]; then
    error "OAUTH2_${provider}_CLIENT_SECRET is required when OAUTH2_${provider}_CLIENT_ID is set"
  fi
  if [ -n "$oauth_secret" ] && [ -z "$oauth_id" ]; then
    error "OAUTH2_${provider}_CLIENT_ID is required when OAUTH2_${provider}_CLIENT_SECRET is set"
  fi
done

feishu_protocol="${OAUTH2_FEISHU_PROTOCOL_VERSION:-v3}"
case "$feishu_protocol" in
  v2|v3) ;;
  *) error "OAUTH2_FEISHU_PROTOCOL_VERSION must be either v2 or v3" ;;
esac

# OAuth endpoints are sent directly to the provider. Validate them here so a
# typo fails before the release container starts.
for feishu_endpoint in OAUTH2_FEISHU_AUTHORIZATION_URI OAUTH2_FEISHU_TOKEN_URI OAUTH2_FEISHU_USER_INFO_URI OAUTH2_FEISHU_REDIRECT_URI; do
  eval "feishu_endpoint_value=\${$feishu_endpoint:-}"
  if [ -n "$feishu_endpoint_value" ]; then
    validate_url "$feishu_endpoint"
  fi
done

for dingtalk_endpoint in OAUTH2_DINGTALK_AUTHORIZE_URI OAUTH2_DINGTALK_BASE_URI OAUTH2_DINGTALK_REDIRECT_URI; do
  eval "dingtalk_endpoint_value=\${$dingtalk_endpoint:-}"
  if [ -n "$dingtalk_endpoint_value" ]; then
    validate_url "$dingtalk_endpoint"
  fi
done
validate_no_trailing_slash OAUTH2_DINGTALK_AUTHORIZE_URI
validate_no_trailing_slash OAUTH2_DINGTALK_BASE_URI

if [ "$errors" -gt 0 ]; then
  echo "Release config validation failed: $errors error(s), $warnings warning(s)." >&2
  exit 1
fi

echo "Release config validation passed with $warnings warning(s)."
