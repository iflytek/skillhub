#!/usr/bin/env python3
"""Minimal Feishu OAuth reference service for local acceptance.

It implements only the three endpoints the public Feishu adapter calls:
  GET  /authorize   -> 302 back to the registered SkillHub callback with a code
  POST /token       -> {code:0, access_token, token_type, expires_in}
  GET  /userinfo    -> {code:0, data:{open_id, union_id, user_id, ..., tenant_key}}

It is a test fixture, never a production identity provider. Start it on a host the
browser and the SkillHub server can both reach; see the companion
feishu-reference-login.sh for the exact environment values.
"""

import json
import os
import sys
import urllib.parse
from http.server import BaseHTTPRequestHandler, HTTPServer

CODE = "mock-code-1"
CLIENT_ID = "feishu-mock-client"
CLIENT_SECRET = "feishu-mock-secret"
OPEN_ID = "ou_mock_reference_user"
TENANT_KEY = "tk_mock_reference"


class Handler(BaseHTTPRequestHandler):
    redirect_uri = "http://127.0.0.1:18095/login/oauth2/code/feishu"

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
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/authorize":
            query = urllib.parse.parse_qs(parsed.query)
            if query.get("client_id", [""])[0] != CLIENT_ID:
                self._json({"code": 1, "msg": "bad client"}, 400)
                return
            redirect = query.get("redirect_uri", [""])[0]
            if redirect != self.redirect_uri:
                self._json({"code": 1, "msg": "unregistered redirect_uri"}, 400)
                return
            location = self.redirect_uri + "?" + urllib.parse.urlencode(
                {"code": CODE, "state": query.get("state", [""])[0]}
            )
            self.send_response(302)
            self.send_header("Location", location)
            self.end_headers()
            return
        if parsed.path == "/userinfo":
            if self.headers.get("Authorization") != "Bearer mock-access-token":
                self._json({"code": 1, "msg": "bad token"}, 401)
                return
            self._json(
                {
                    "code": 0,
                    "msg": "ok",
                    "data": {
                        "open_id": OPEN_ID,
                        "union_id": "on_mock_reference_user",
                        "user_id": "u_mock_reference_user",
                        "name": "参考服务员工",
                        "en_name": "Reference Employee",
                        "enterprise_email": "reference@example.test",
                        "email": "reference@example.test",
                        "tenant_key": TENANT_KEY,
                        "avatar_url": "",
                    },
                }
            )
            return
        self._json({"code": 1, "msg": "not found"}, 404)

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
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path != "/token":
            self._json({"code": 1, "msg": "not found"}, 404)
            return
        try:
            body = json.loads(self._read_body())
        except Exception:
            self._json({"code": 1, "msg": "bad json"}, 400)
            return
        if (
            body.get("grant_type") != "authorization_code"
            or body.get("code") != CODE
            or body.get("client_id") != CLIENT_ID
            or body.get("client_secret") != CLIENT_SECRET
        ):
            self._json({"code": 1, "msg": "invalid grant"}, 400)
            return
        self._json(
            {
                "code": 0,
                "access_token": "mock-access-token",
                "token_type": "Bearer",
                "expires_in": 7200,
                "refresh_token": "mock-refresh",
            }
        )


if __name__ == "__main__":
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
    HTTPServer(("0.0.0.0", port), Handler).serve_forever()
