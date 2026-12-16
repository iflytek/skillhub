"""Route a single HTTPS-origin cookie jar to either internal backend like a TLS ingress."""
import copy
import json
import os
import time
from http.client import HTTPConnection
from http.cookiejar import CookieJar
from urllib.parse import unquote
from urllib.request import Request

from provider import BASE

A, B = 'node-a', 'node-b'
API = '/api/v1'
AUTH = API + '/auth'
OWNER = 'test-owner'


def wait_for(node):
    end = time.monotonic() + 300
    while time.monotonic() < end:
        conn = HTTPConnection(node, 8080, timeout=3)
        try:
            conn.request('GET', '/actuator/health')
            if conn.getresponse().status == 200:
                return
        except OSError:
            pass  # The name and listener become available during startup.
        finally:
            conn.close()
        time.sleep(1)
    raise RuntimeError(f'{node} did not become healthy')


class Browser:
    def __init__(self, token=None):
        self.jar = CookieJar()
        self.token = token

    def snapshot(self):
        other = Browser()
        for cookie in self.jar:
            other.jar.set_cookie(copy.copy(cookie))
        return other

    def send(self, node, method, path, body=None, *, expect=200, headers=None):
        request = Request(BASE + path, method=method)
        self.jar.add_cookie_header(request)
        fields = dict(request.header_items())
        fields.update({'Host': 'hub.test', 'X-Forwarded-Proto': 'https',
                       'X-Forwarded-Port': '443', 'Origin': BASE})
        if self.token:
            fields['Authorization'] = 'Bearer ' + self.token
        if isinstance(body, dict):
            body = json.dumps(body).encode()
            fields['Content-Type'] = 'application/json'
        fields.update(headers or {})
        conn = HTTPConnection(node, 8080, timeout=25)
        try:
            conn.request(method, path, body, fields)
            response = conn.getresponse()
            data = response.read()
            self.jar.extract_cookies(response, request)
        finally:
            conn.close()
        statuses = (expect,) if isinstance(expect, int) else expect
        if response.status not in statuses:
            # Never print query strings, confirmation handles, headers, assertions or response bodies.
            endpoint = path.split('?')[0].split('/confirmation')[0]
            raise AssertionError(f'{node} {method} {endpoint}: HTTP {response.status}, expected {statuses}')
        return response, data

    def api(self, node, method, path, body=None, expect=200):
        headers = {}
        if method != 'GET':
            self.send(node, 'GET', AUTH + '/providers')
            token = next(c.value for c in self.jar if c.name == 'XSRF-TOKEN')
            headers['X-XSRF-TOKEN'] = unquote(token)
        response, data = self.send(node, method, path, body, expect=expect, headers=headers)
        if response.status == 200:
            return json.loads(data).get('data')

    def me(self, node, uid):
        profile = self.api(node, 'GET', AUTH + '/me', expect=200 if uid else 401)
        if uid:
            assert profile['userId'] == uid, f'{node}: wrong session principal'

    def file(self, node, team, expected):
        path = f'{API}/skills/{team}/guide/versions/1.0.0/file?path=SKILL.md'
        response, content = self.send(node, 'GET', path, expect=expected)
        if response.status == 200:
            assert response.headers.get_content_type() == 'application/octet-stream'
            assert content == guide(team), f'{node}: wrong file bytes for {team}'
        else:
            assert guide(team) not in content
        return response.status


def owner():
    browser = Browser()
    data = browser.api(A, 'POST', AUTH + '/local/login',
                       dict(username='owner', password=os.environ['ADMIN_PASSWORD']))
    assert data['userId'] == OWNER
    return browser


def guide(team):
    return f'---\nname: guide\ndescription: {team} onboarding\n---\nOnly for {team}.\n'.encode()
