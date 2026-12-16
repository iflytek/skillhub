#!/usr/bin/env python3
"""Public OAuth protocol fixture, never a production identity provider.

The standalone Feishu /authorize, /token and /userinfo routes retain the
configuration in feishu-reference-login.sh. PublicOAuthFlowIntegrationTest
uses --matrix on loopback with a private callback port and synthetic clients.
"""

import base64
import hashlib
import json
import os
import secrets
import sys
import threading
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

EMAIL = "reference@example.test"
CLIENT_ID = "feishu-mock-client"
CLIENT_SECRET = "feishu-mock-secret"
OPEN_ID = "ou_mock_reference_user"
TENANT_KEY = "tk_mock_reference"
SCOPES = {"github": {"read:user", "user:email"}, "gitlab": {"read_user", "email"},
          "feishu": set(), "dingtalk": {"openid"}}


def profile(provider, scenario):
    # Identical GitHub/GitLab IDs and a shared employee email are intentional.
    subject = 731008 if scenario == "conflict" else 731007
    if provider == "feishu":
        name, value = "open_id", OPEN_ID if scenario != "conflict" else "ou_conflict"
        data = dict(union_id="on_mock_reference_user", user_id="u_mock_reference_user",
                    name="参考服务员工", en_name="Reference Employee", enterprise_email=EMAIL,
                    email=EMAIL, tenant_key=TENANT_KEY, avatar_url="")
    elif provider == "dingtalk":
        name, value = "unionId", "union_reference" if scenario != "conflict" else "union_conflict"
        data = dict(openId="open_reference", userId="employee", nick="DingTalk user", email=EMAIL)
    elif provider == "github":
        name, value = "id", subject
        data = dict(login="github-reference")  # verified email comes from /user/emails
    else:
        name, value = "id", subject
        data = dict(username="gitlab-reference", email=EMAIL, confirmed_at="2026-01-01T00:00:00Z")
    if scenario != "missing":
        data[name] = value
    return dict(code=0, msg="ok", data=data) if provider == "feishu" else data


def parameters(query):
    return {k: v[0] for k, v in urllib.parse.parse_qs(query).items() if len(v) == 1}


def challenge(verifier):
    digest = hashlib.sha256(verifier.encode()).digest()
    return base64.urlsafe_b64encode(digest).decode().rstrip("=")


class Handler(BaseHTTPRequestHandler):
    redirect_uri = "http://127.0.0.1:18095/login/oauth2/code/feishu"
    matrix = False

    def route(self):
        path = urllib.parse.urlsplit(self.path).path
        if not self.matrix:
            return "feishu", path
        provider, _, endpoint = path.removeprefix("/").partition("/")
        if provider not in SCOPES:
            return None, None
        return provider, "/" + endpoint

    def callback(self, provider):
        if self.matrix:
            return f"http://127.0.0.1:{self.server.callback_port}/login/oauth2/code/{provider}"
        return self.redirect_uri

    def client(self, provider):
        return (f"{provider}-client", f"{provider}-fixture") if self.matrix else (CLIENT_ID, CLIENT_SECRET)

    def log_message(self, fmt, *args):  # keep stdout quiet
        pass

    def _json(self, obj, status=200):
        body = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        provider, path = self.route()
        if path == "/authorize":
            return self.authorize(provider, parameters(urllib.parse.urlsplit(self.path).query))
        if self.matrix and path == "/events":
            return self._json(self.server.events.pop(provider, []))
        if path != "/userinfo" and not (provider == "github" and path == "/user/emails"):
            return self._json({"error": "not_found"}, 404)
        if provider == "dingtalk":
            token = self.headers.get("x-acs-dingtalk-access-token")
        else:
            token = self.headers.get("Authorization", "")
            token = token[7:] if token.startswith("Bearer ") else None
        scenario = self.server.tokens.get((provider, token))
        if not scenario:
            return self._json({"error": "invalid_token"}, 401)
        self.record(provider, path)
        if path == "/user/emails":
            return self._json([dict(email=EMAIL, primary=True, verified=True)])
        self._json(profile(provider, scenario))

    def record(self, provider, event):
        if self.matrix:
            self.server.events.setdefault(provider, []).append(event)

    def authorize(self, provider, query):
        redirect = self.callback(provider)
        if (query.get("client_id") != self.client(provider)[0] or query.get("redirect_uri") != redirect
                or not query.get("state") or query.get("response_type") != "code"
                or set(query.get("scope", "").split()) != SCOPES[provider]):
            return self._json({"error": "invalid_request"}, 400)
        if provider == "dingtalk" and (query.get("prompt") != "consent" or "nonce" in query
                                      or "code_challenge" in query):
            return self._json({"error": "invalid_request"}, 400)
        pkce = query.get("code_challenge")
        if pkce and query.get("code_challenge_method") != "S256":
            return self._json({"error": "invalid_request"}, 400)
        result = {"state": query["state"]}
        scenario = query.get("scenario", "success") if self.matrix else "success"
        if scenario == "cancel":
            result["error"] = "access_denied"
        else:
            code = secrets.token_urlsafe(24)
            self.server.grants[provider, code] = (scenario, pkce)
            result["code"] = code
        self.send_response(302)
        self.send_header("Location", redirect + "?" + urllib.parse.urlencode(result))
        self.end_headers()

    def _read_body(self):
        # Spring's RestClient sends this request chunked; accept both framings.
        if self.headers.get("Transfer-Encoding", "").lower() == "chunked":
            chunks = []
            while True:
                line = self.rfile.readline().strip()
                size = int(line.split(b";")[0], 16) if line else 0
                if size == 0:
                    self.rfile.readline()
                    break
                chunks.append(self.rfile.read(size))
                self.rfile.read(2)
            return b"".join(chunks)
        length = int(self.headers.get("Content-Length", 0))
        return self.rfile.read(length) if length else b"{}"

    def do_POST(self):
        provider, path = self.route()
        if path != "/token":
            return self._json({"error": "not_found"}, 404)
        client, secret = self.client(provider)
        raw = self._read_body()
        if provider in ("github", "gitlab"):
            basic = base64.b64encode(f"{client}:{secret}".encode()).decode()
            if (self.headers.get_content_type() != "application/x-www-form-urlencoded"
                    or self.headers.get("Authorization") != "Basic " + basic):
                return self._json({"error": "invalid_client"}, 401)
            body = parameters(raw.decode())
        else:
            if self.headers.get_content_type() != "application/json":
                return self._json({"error": "invalid_request"}, 400)
            try:
                body = json.loads(raw)
            except ValueError:
                return self._json({"error": "invalid_request"}, 400)
            fields = ("clientId", "clientSecret") if provider == "dingtalk" else ("client_id", "client_secret")
            if not isinstance(body, dict) or (body.get(fields[0]), body.get(fields[1])) != (client, secret):
                return self._json({"error": "invalid_client"}, 401)
        grant_type = body.get("grantType" if provider == "dingtalk" else "grant_type")
        if (grant_type != "authorization_code" or not isinstance(body.get("code"), str)
                or (provider != "dingtalk" and body.get("redirect_uri") != self.callback(provider))):
            return self._json({"error": "invalid_request"}, 400)
        grant = self.server.grants.pop((provider, body["code"]), None)
        if not grant or (grant[1] and challenge(body.get("code_verifier", "")) != grant[1]):
            self.record(provider, "invalid_grant")
            return self._json({"error": "invalid_grant"}, 400)
        self.record(provider, "/token")
        token = "fixture-" + secrets.token_urlsafe(24)
        self.server.tokens[provider, token] = grant[0]
        if provider == "dingtalk":
            return self._json(dict(accessToken=token, expireIn=7200))
        response = dict(access_token=token, token_type="Bearer", expires_in=7200)
        if provider == "feishu":
            response["code"] = 0
        self._json(response)


def serve(host, port):
    with HTTPServer((host, port), Handler) as server:
        server.grants = {}
        server.tokens = {}
        server.events = {}
        if Handler.matrix:
            print(server.server_port, flush=True)
            # Spring selects its own port after the provider URLs are configured.
            callback = sys.stdin.readline()
            if not callback:
                return
            server.callback_port = int(callback)
            # EOF also closes the fixture if the test JVM is interrupted.
            threading.Thread(target=server.serve_forever, daemon=True).start()
            sys.stdin.read()
            server.shutdown()
            return
        server.serve_forever()


if __name__ == "__main__":
    if sys.argv[1:] == ["--matrix"]:
        Handler.matrix = True
        serve("127.0.0.1", 0)
        sys.exit(0)
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 9000
    redirect_uri = os.getenv("OAUTH2_FEISHU_REDIRECT_URI", Handler.redirect_uri)
    parsed = urllib.parse.urlsplit(redirect_uri)
    if (
        not all("!" <= char <= "~" for char in redirect_uri)
        or "\\" in redirect_uri
        or parsed.scheme not in {"http", "https"}
        or not parsed.hostname
        or parsed.username is not None
        or "?" in redirect_uri
        or "#" in redirect_uri
    ):
        raise SystemExit("Configure a valid HTTP(S) OAUTH2_FEISHU_REDIRECT_URI without credentials, query, or fragment.")
    Handler.redirect_uri = redirect_uri
    serve("0.0.0.0", port)
