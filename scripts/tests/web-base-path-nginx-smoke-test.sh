#!/bin/sh
set -eu

# Real container smoke test: runs the actual pinned Nginx entrypoint with the
# repo's nginx template + 20-base-path.sh, then verifies over HTTP that a
# sub-path deployment serves real assets (not the SPA fallback) and redirects
# the bare prefix. This catches routing regressions that a text-only check
# cannot (e.g. assets falling through to index.html).

if ! command -v docker >/dev/null 2>&1; then
  printf '%s\n' 'web-base-path-nginx-smoke-test skipped (docker unavailable)'
  exit 0
fi

ROOT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
NGINX_IMAGE="${NGINX_SMOKE_IMAGE:-nginx:1.30.7-trixie}"
name="skillhub-base-path-smoke-$$"

tmp=$(mktemp -d)
# Every host-side HTTP probe targets the locally published container port.
export no_proxy="127.0.0.1,${no_proxy:-${NO_PROXY:-}}"
# The bind-mounted fixtures must be readable by the unprivileged Nginx worker.
umask 022
cleanup() {
  docker rm -f "$name" "$name-fixed" "$name-default" "$name-trusted" >/dev/null 2>&1 || true
  if [ -n "${acs_pid:-}" ]; then
    kill "$acs_pid" 2>/dev/null || true
    wait "$acs_pid" 2>/dev/null || true
  fi
  rm -rf "$tmp"
}
trap cleanup EXIT

published_port() {
  docker inspect --format '{{(index (index .NetworkSettings.Ports "80/tcp") 0).HostPort}}' "$1"
}

html="$tmp/html"
mkdir -p "$html/assets" "$html/registry"
printf '%s\n' 'INDEX_HTML_MARKER' >"$html/index.html"
printf '%s\n' 'APP_JS_MARKER' >"$html/assets/app.js"
install -m 0644 "$ROOT_DIR/web/src/docs/skill.md.template" "$html/registry/skill.md.template"
cp "$ROOT_DIR/web/runtime-config.js.template" "$html/runtime-config.js.template"

# The image build chmods the entrypoint scripts; here we mount a copy and make it
# executable, since the nginx entrypoint silently ignores non-executable *.sh.
entrypoint_d="$tmp/entrypoint.d"
mkdir -p "$entrypoint_d"
cp "$ROOT_DIR/web/docker-entrypoint.d/20-base-path.sh" "$entrypoint_d/20-base-path.sh"
cp "$ROOT_DIR/web/docker-entrypoint.d/30-runtime-config.sh" "$entrypoint_d/30-runtime-config.sh"
chmod +x "$entrypoint_d/20-base-path.sh" "$entrypoint_d/30-runtime-config.sh"

if ! docker run -d --name "$name" \
    -p 127.0.0.1::80 \
    -e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
    -e SKILLHUB_API_UPSTREAM=http://127.0.0.1:9 \
    -e SKILLHUB_TRUST_FORWARDED_PROTO=false \
    -e SKILLHUB_WEB_BASE_PATH=/skillhub/ \
    -e SKILLHUB_PUBLIC_BASE_URL=https://skill.example.com/skillhub \
    -v "$html:/usr/share/nginx/html" \
    -v "$ROOT_DIR/web/nginx.conf.template:/etc/nginx/templates/default.conf.template:ro" \
    -v "$entrypoint_d/20-base-path.sh:/docker-entrypoint.d/20-base-path.sh:ro" \
    -v "$entrypoint_d/30-runtime-config.sh:/docker-entrypoint.d/30-runtime-config.sh:ro" \
    "$NGINX_IMAGE" >/dev/null; then
  echo 'nginx container failed to start' >&2
  exit 1
fi

port=$(published_port "$name")
base="http://127.0.0.1:$port"
ready=0
i=0
while [ "$i" -lt 30 ]; do
  if curl -fsS -o /dev/null "$base/nginx-health" 2>/dev/null; then
    ready=1
    break
  fi
  i=$((i + 1))
  sleep 1
done
if [ "$ready" -ne 1 ]; then
  echo 'nginx did not become ready' >&2
  docker logs "$name" >&2 || true
  exit 1
fi

# Asset under the sub-path must serve the real file, not the SPA fallback.
asset=$(curl -fsS "$base/skillhub/assets/app.js")
if [ "$asset" != 'APP_JS_MARKER' ]; then
  echo "sub-path asset must serve the real file, got: $asset" >&2
  exit 1
fi

# App route under the sub-path falls back to index.html (SPA).
index=$(curl -fsS "$base/skillhub/dashboard")
if [ "$index" != 'INDEX_HTML_MARKER' ]; then
  echo "sub-path SPA route must serve index.html, got: $index" >&2
  exit 1
fi

# The SPA shell must revalidate on every navigation so a deployment upgrade
# cannot leave browsers referencing fingerprinted chunks from the old version.
cache_control=$(curl -fsS -o /dev/null -D - "$base/skillhub/dashboard" \
  | awk 'tolower($1) == "cache-control:" { sub(/^[^:]*:[[:space:]]*/, ""); print }' \
  | tr -d '\r')
if [ "$cache_control" != 'no-cache, must-revalidate' ]; then
  echo "SPA routes must require revalidation, got Cache-Control: $cache_control" >&2
  exit 1
fi

# A failed callback proxy request and the shared confirmation page must both
# keep authentication data out of the image's access and error logs.
cas_callback="$base/skillhub/api/v1/auth/enterprise/cas/opaque-handle/callback?ticket=ST-cas-log-fixture&state=cas-state-log-fixture"
cas_confirmation="$base/skillhub/api/v1/auth/enterprise/confirmation/cas-attempt-log-fixture"
confirmation_page="$base/skillhub/login/organization-confirmation?attempt=cas-attempt-log-fixture"
for target in "$cas_callback" "$cas_confirmation"; do
  status=$(curl -sS -o /dev/null -w '%{http_code}' -e "$confirmation_page" "$target")
  if [ "$status" != 502 ]; then
    echo "CAS API route must reach the configured upstream, got HTTP $status" >&2
    exit 1
  fi
done
if ! curl -fsS -D "$tmp/cas-confirmation-headers" "$confirmation_page" | grep -Fq INDEX_HTML_MARKER; then
  echo 'confirmation page did not serve the SPA' >&2
  exit 1
fi
if ! grep -iq '^Referrer-Policy: no-referrer' "$tmp/cas-confirmation-headers"; then
  echo 'confirmation page must suppress referrers' >&2
  exit 1
fi
saml_api="$base/skillhub/api/v1/auth/enterprise/saml"
saml_page="$base/skillhub/login/organization-confirmation?attempt=saml-log-fixture"
for target in "$saml_api/opaque-handle/acs" "$saml_api/confirmations/saml-log-fixture/accept"; do
  status=$(curl -sS -o /dev/null -w '%{http_code}' -e "$saml_page" \
    --data 'RelayState=saml-state-fixture&SAMLResponse=saml-response-fixture' "$target")
  [ "$status" = 502 ] || { echo "SAML POST did not reach upstream: $status" >&2; exit 1; }
done
if docker logs "$name" 2>&1 | grep -Eq 'saml-(log|state|response)-fixture'; then
  echo 'Nginx logged SAML authentication material' >&2
  exit 1
fi
if docker logs "$name" 2>&1 | grep -Eq 'ST-cas-log-fixture|cas-state-log-fixture|cas-attempt-log-fixture'; then
  echo 'Nginx logged CAS authentication material' >&2
  exit 1
fi
# Ordinary API paths retain normalized access records and upstream failure diagnostics.
status=$(curl -sS -o /dev/null -w '%{http_code}' "$base/skillhub/api/ordinary-diagnostic")
[ "$status" = 502 ]
docker logs "$name" >"$tmp/failed-proxy.log" 2>&1
grep -F '"POST /api/v1/auth/enterprise/saml/[redacted] HTTP/1.1" 502 ' "$tmp/failed-proxy.log" | grep -Eq ' 502$'
grep -F '"GET /api/ordinary-diagnostic HTTP/1.1" 502 ' "$tmp/failed-proxy.log" | grep -Eq ' 502$'
grep -E 'connect\(\) failed.*ordinary-diagnostic' "$tmp/failed-proxy.log" >/dev/null

# Bare prefix redirects to the trailing-slash form.
code=$(curl -s -o /dev/null -w '%{http_code}' "$base/skillhub")
if [ "$code" != '301' ]; then
  echo "bare prefix must 301-redirect, got: $code" >&2
  exit 1
fi
location=$(curl -s -o /dev/null -D - "$base/skillhub" | awk 'tolower($1) == "location:" { print $2 }' | tr -d '\r')
if [ "$location" != '/skillhub/' ]; then
  echo "bare prefix redirect must stay relative to preserve an upstream HTTPS scheme, got: $location" >&2
  exit 1
fi

# The Agent bootstrap guide derives a configured registry from the URL used to
# fetch it and is reachable through its single route under the configured path.
guide=$(curl -fsS "$base/skillhub/registry/skill.md")
printf '%s' "$guide" | grep -F 'removing the trailing `/registry/skill.md` from the URL used to fetch this guide' >/dev/null
printf '%s' "$guide" | grep -F '4. `https://skill.xfyun.cn`.' >/dev/null
printf '%s' "$guide" | grep -F 'sibling `.skillhub/metadata.json`' >/dev/null
printf '%s' "$guide" | grep -F '  --registry <registry> \' >/dev/null
printf '%s' "$guide" | grep -F 'skillhub install @global/skillhub-cli' >/dev/null
printf '%s' "$guide" | grep -F 'npm install --global @astron-team/skillhub' >/dev/null
printf '%s' "$guide" | grep -F 'ask before querying another registry' >/dev/null
printf '%s' "$guide" | grep -F 'skillhub login --registry <registry>' >/dev/null
cache_control=$(curl -sSI "$base/skillhub/registry/skill.md" | awk -F': ' 'tolower($1) == "cache-control" { print $2 }' | tr -d '\r')
if [ "$cache_control" != 'no-cache' ]; then
  echo "Agent guide must be revalidated instead of cached indefinitely, got: $cache_control" >&2
  exit 1
fi

# The guide URL is the sole source of registry identity. Reject malformed Host
# values even when SKILLHUB_PUBLIC_BASE_URL configures the surrounding UI.
explicit_hostile_status=$(docker exec "$name" curl --noproxy '*' -sS -o /dev/null -w '%{http_code}' \
  -H 'Host: evil.example;echo_injected' http://127.0.0.1/skillhub/registry/skill.md)
if [ "$explicit_hostile_status" != 400 ]; then
  echo "Agent guide must reject a hostile Host, got: $explicit_hostile_status" >&2
  exit 1
fi

for template_path in /registry/skill.md.template /skillhub/registry/skill.md.template; do
  template_status=$(curl -sS -o /dev/null -w '%{http_code}' "$base$template_path")
  if [ "$template_status" != 404 ]; then
    echo "Agent guide template must not be public at $template_path, got: $template_status" >&2
    exit 1
  fi
done

docker rm -f "$name" >/dev/null 2>&1 || true

# With no explicit public URL, the guide must derive the registry from the
# sanitized request scheme, Host (including port), and deployment base path.
default_html="$tmp/default-html"
mkdir -p "$default_html/assets" "$default_html/registry"
printf '%s\n' 'INDEX_HTML_MARKER' >"$default_html/index.html"
install -m 0644 "$ROOT_DIR/web/src/docs/skill.md.template" "$default_html/registry/skill.md.template"
cp "$ROOT_DIR/web/runtime-config.js.template" "$default_html/runtime-config.js.template"
name_default="$name-default"
docker run -d --name "$name_default" \
  -p 127.0.0.1::80 \
  -e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
  -e SKILLHUB_API_UPSTREAM=http://127.0.0.1:9 \
  -e SKILLHUB_TRUST_FORWARDED_PROTO=false \
  -e SKILLHUB_WEB_BASE_PATH=/skillhub/ \
  -v "$default_html:/usr/share/nginx/html" \
  -v "$ROOT_DIR/web/nginx.conf.template:/etc/nginx/templates/default.conf.template:ro" \
  -v "$entrypoint_d/20-base-path.sh:/docker-entrypoint.d/20-base-path.sh:ro" \
  -v "$entrypoint_d/30-runtime-config.sh:/docker-entrypoint.d/30-runtime-config.sh:ro" \
  "$NGINX_IMAGE" >/dev/null

port_default=$(published_port "$name_default")
default_base="http://127.0.0.1:$port_default"
i=0
until curl -fsS -o /dev/null "$default_base/nginx-health" 2>/dev/null; do
  i=$((i + 1))
  if [ "$i" -ge 30 ]; then
    echo 'nginx (default public URL) did not become ready' >&2
    docker logs "$name_default" >&2 || true
    exit 1
  fi
  sleep 1
done
default_guide=$(curl -fsS "$default_base/skillhub/registry/skill.md")
printf '%s' "$default_guide" | grep -F 'removing the trailing `/registry/skill.md` from the URL used to fetch this guide' >/dev/null
untrusted_https=$(curl -fsS -H 'X-Forwarded-Proto: https' "$default_base/skillhub/registry/skill.md")
printf '%s' "$untrusted_https" | grep -F '4. `https://skill.xfyun.cn`.' >/dev/null
if printf '%s' "$default_guide" | grep -F '__SKILLHUB_PUBLIC_BASE_URL__' >/dev/null; then
  echo 'default Agent guide must not expose the runtime URL marker' >&2
  exit 1
fi
for hostile_host in 'evil.example;echo_injected' 'evil.example$(id)' 'evil.example&whoami'; do
  hostile_status=$(docker exec "$name_default" curl --noproxy '*' -sS -o /tmp/hostile-response -w '%{http_code}' \
    -H "Host: $hostile_host" http://127.0.0.1/skillhub/registry/skill.md)
  if [ "$hostile_status" != 400 ]; then
    echo "dynamic Agent guide must reject hostile Host, got $hostile_status for $hostile_host" >&2
    exit 1
  fi
  if docker exec "$name_default" grep -F "$hostile_host" /tmp/hostile-response >/dev/null 2>&1; then
    echo 'dynamic Agent guide must not echo a hostile Host' >&2
    exit 1
  fi
done
docker rm -f "$name_default" >/dev/null 2>&1 || true

# A trusted proxy may supply one exact canonical scheme. Comma-separated or
# otherwise malformed values retain the direct request scheme.
trusted_html="$tmp/trusted-html"
mkdir -p "$trusted_html/assets" "$trusted_html/registry"
printf '%s\n' 'INDEX_HTML_MARKER' >"$trusted_html/index.html"
install -m 0644 "$ROOT_DIR/web/src/docs/skill.md.template" "$trusted_html/registry/skill.md.template"
cp "$ROOT_DIR/web/runtime-config.js.template" "$trusted_html/runtime-config.js.template"
name_trusted="$name-trusted"
# A private Unix socket lets the real proxy send the form to a body-reading
# application without publishing a backend port or pulling a second image.
mkdir "$tmp/upstream"
python3 - "$tmp/upstream/acs.sock" <<'PY' &
import os
import socketserver
import sys
from http.server import BaseHTTPRequestHandler
from urllib.parse import parse_qs

class ACS(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get('Content-Length', '0')))
        expected = {'RelayState': ['saml-success-relay'], 'SAMLResponse': ['saml-success-response+/=']}
        if (self.path != '/api/v1/auth/enterprise/saml/opaque-handle/acs'
                or self.headers.get_content_type() != 'application/x-www-form-urlencoded'
                or self.headers.get('Origin') != 'https://idp.example.org'
                or self.headers.get('X-Forwarded-Proto') != 'https'
                or self.headers.get('X-Forwarded-Prefix') != '/skillhub'
                or parse_qs(body.decode('ascii'), strict_parsing=True) != expected):
            self.send_error(400)
            return
        self.send_response(303)
        self.send_header('Location', '/skillhub/login/organization-confirmation?attempt=saml-success-attempt')
        self.end_headers()

with socketserver.UnixStreamServer(sys.argv[1], ACS) as upstream:
    os.chmod(sys.argv[1], 0o666)
    upstream.serve_forever()
PY
acs_pid=$!
docker run -d --name "$name_trusted" \
  -p 127.0.0.1::80 \
  -e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
  -e SKILLHUB_API_UPSTREAM=http://unix:/saml-upstream/acs.sock \
  -e SKILLHUB_WEB_AUTH_ENTERPRISE_SAML_ENABLED=true \
  -v "$tmp/upstream:/saml-upstream:ro" \
  -e SKILLHUB_TRUST_FORWARDED_PROTO=true \
  -e SKILLHUB_WEB_BASE_PATH=/skillhub/ \
  -v "$trusted_html:/usr/share/nginx/html" \
  -v "$ROOT_DIR/web/nginx.conf.template:/etc/nginx/templates/default.conf.template:ro" \
  -v "$entrypoint_d/20-base-path.sh:/docker-entrypoint.d/20-base-path.sh:ro" \
  -v "$entrypoint_d/30-runtime-config.sh:/docker-entrypoint.d/30-runtime-config.sh:ro" \
  "$NGINX_IMAGE" >/dev/null
port_trusted=$(published_port "$name_trusted")
trusted_base="http://127.0.0.1:$port_trusted"
i=0
until curl -fsS -o /dev/null "$trusted_base/nginx-health" 2>/dev/null; do
  i=$((i + 1))
  if [ "$i" -ge 30 ]; then
    echo 'nginx (trusted proxy) did not become ready' >&2
    docker logs "$name_trusted" >&2 || true
    exit 1
  fi
  sleep 1
done
acs=/api/v1/auth/enterprise/saml/opaque-handle/acs
status=$(curl -sS -o /dev/null -D "$tmp/saml-headers" -w '%{http_code}' \
  -H 'Origin: https://idp.example.org' -H 'X-Forwarded-Proto: https' \
  -e 'https://idp.example.org/sso?state=saml-success-referrer' \
  --data-urlencode 'RelayState=saml-success-relay' --data-urlencode 'SAMLResponse=saml-success-response+/=' \
  "$trusted_base/skillhub$acs")
[ "$status" = 303 ] || { echo "ACS upstream did not accept the form: $status" >&2; exit 1; }
location=$(awk 'tolower($1) == "location:" {print $2}' "$tmp/saml-headers" | tr -d '\r')
[ "$location" = '/skillhub/login/organization-confirmation?attempt=saml-success-attempt' ]
curl -fsS "$trusted_base$location" | grep -Fq INDEX_HTML_MARKER
docker logs "$name_trusted" >"$tmp/success-proxy.log" 2>&1
grep -F '"POST /api/v1/auth/enterprise/saml/[redacted] HTTP/1.1" 303 ' "$tmp/success-proxy.log" | grep -Eq ' 303$'
if grep -Fq 'saml-success-' "$tmp/success-proxy.log"; then
  echo 'Nginx logged sensitive fields from a successful SAML POST' >&2
  exit 1
fi
curl -fsS "$trusted_base/skillhub/runtime-config.js" | grep -Fq 'authEnterpriseSamlEnabled: "true"'
trusted_https=$(curl -fsS -H 'X-Forwarded-Proto: https' "$trusted_base/skillhub/registry/skill.md")
printf '%s' "$trusted_https" | grep -F 'removing the trailing `/registry/skill.md` from the URL used to fetch this guide' >/dev/null
trusted_malformed=$(curl -fsS -H 'X-Forwarded-Proto: https,http' "$trusted_base/skillhub/registry/skill.md")
printf '%s' "$trusted_malformed" | grep -F '4. `https://skill.xfyun.cn`.' >/dev/null
docker rm -f "$name_trusted" >/dev/null 2>&1 || true

# Fixed-base image served via the bundled deploy configs: assets are baked under
# /fixed/, a baked-base marker is present, and SKILLHUB_WEB_BASE_PATH is passed as
# an empty string (as compose.release.yml / k8s do). Routing must follow the baked
# base, not fall back to root. Reproduces the reported P1 regression.
fixed_html="$tmp/fixed-html"
mkdir -p "$fixed_html/assets"
printf '%s\n' 'INDEX_HTML_MARKER' >"$fixed_html/index.html"
printf '%s\n' 'FIXED_APP_JS_MARKER' >"$fixed_html/assets/app.js"
baked_file="$tmp/baked-base-path"
printf '%s' '/fixed/' >"$baked_file"
fixed_name="$name-fixed"

docker run -d --name "$fixed_name" \
  -p 127.0.0.1::80 \
  -e NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
  -e SKILLHUB_API_UPSTREAM=http://127.0.0.1:9 \
  -e SKILLHUB_TRUST_FORWARDED_PROTO=false \
  -e SKILLHUB_WEB_BASE_PATH= \
  -e SKILLHUB_WEB_BAKED_BASE_PATH_FILE=/etc/skillhub/baked-base-path \
  -v "$fixed_html:/usr/share/nginx/html:ro" \
  -v "$baked_file:/etc/skillhub/baked-base-path:ro" \
  -v "$ROOT_DIR/web/nginx.conf.template:/etc/nginx/templates/default.conf.template:ro" \
  -v "$entrypoint_d/20-base-path.sh:/docker-entrypoint.d/20-base-path.sh:ro" \
  "$NGINX_IMAGE" >/dev/null

fixed_port=$(published_port "$fixed_name")
fixed_base="http://127.0.0.1:$fixed_port"
ready=0
i=0
while [ "$i" -lt 30 ]; do
  if curl -fsS -o /dev/null "$fixed_base/nginx-health" 2>/dev/null; then
    ready=1
    break
  fi
  i=$((i + 1))
  sleep 1
done
if [ "$ready" -ne 1 ]; then
  echo 'nginx (fixed-base) did not become ready' >&2
  docker logs "$fixed_name" >&2 || true
  exit 1
fi

fixed_asset=$(curl -fsS "$fixed_base/fixed/assets/app.js")
if [ "$fixed_asset" != 'FIXED_APP_JS_MARKER' ]; then
  echo "fixed-base asset must serve the real file, got: $fixed_asset" >&2
  exit 1
fi

# Compose overrides the Dockerfile HEALTHCHECK. Execute both deployment commands
# in the actual base image so a missing executable cannot silently break rollout.
python3 - "$ROOT_DIR" "$fixed_name" <<'PY'
import json
import os
import subprocess
import sys

root, container = sys.argv[1:]
for files in (("compose.release.yml",), ("docker-compose.yml", "docker-compose.staging.yml")):
    filename = files[-1]
    compose_files = [arg for file in files for arg in ("-f", f"{root}/{file}")]
    rendered = subprocess.run(
        ["docker", "compose", "--env-file", "/dev/null", *compose_files,
         "config", "--format", "json"],
        check=True, capture_output=True, text=True,
        env={**os.environ, "SKILLHUB_DOWNLOAD_ANON_COOKIE_SECRET": "nginx-smoke-render-only"},
    )
    command = json.loads(rendered.stdout)["services"]["web"]["healthcheck"]["test"]
    if command[0] != "CMD":
        raise SystemExit(f"{filename}: expected an executable health check")
    result = subprocess.run(["docker", "exec", container, *command[1:]], capture_output=True)
    if result.returncode:
        raise SystemExit(f"{filename}: Web health check failed in the Nginx image")
PY

printf '%s\n' 'web-base-path-nginx-smoke-test passed'
