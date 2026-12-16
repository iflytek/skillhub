"""Exercise connection administration and employee sign-in through the public endpoints."""
import ssl
from http.client import HTTPSConnection
from urllib.parse import parse_qsl, urlencode, urlsplit
from xml.etree import ElementTree as ET

import provider
from client import A, B, AUTH, Browser, OWNER
from provider import AGENT, APP, BASE, CORP, ISSUER, SECRET, SUBJECT

ENTERPRISE = AUTH + '/enterprise'
DIRECTORIES = ('ldap', 'ad')
SIGNED_POST = ('saml', 'gateway')
WORKPLACE = ('feishu', 'dingtalk', 'wecom')


def settings(protocol):
    if protocol in DIRECTORIES:
        return dict(authority=protocol, url='ldaps://directory.test:1636', baseDn='dc=fixture,dc=test',
                    directoryType='OPENLDAP' if protocol == 'ldap' else 'ACTIVE_DIRECTORY',
                    bindDn='cn=reader,dc=fixture,dc=test')
    if protocol == 'cas':
        return dict(authority='school', serverUrl=ISSUER + '/cas', version='CAS_3_0')
    if protocol == 'feishu':
        return dict(appId='cli_fixture', tenantKeys=[CORP], authorizeUri=ISSUER + '/feishu/authorize',
                    tokenUri=ISSUER + '/feishu/token', userInfoUri=ISSUER + '/feishu/user')
    if protocol == 'dingtalk':
        return dict(appKey=APP)
    if protocol == 'wecom':
        return dict(corpId=CORP, appId=AGENT)
    if protocol == 'gateway':
        return provider.gateway_settings()
    raise ValueError('Unsupported protocol')


def redirect(browser, node, path, form=None):
    headers = {'Content-Type': 'application/x-www-form-urlencoded', 'Origin': ISSUER} if form else {}
    response, _ = browser.send(node, 'POST' if form else 'GET', path, urlencode(form) if form else None,
                               headers=headers, expect=(302, 303))
    return urlsplit(response.headers['Location'])


class Login:
    def __init__(self, admin, org, name, member):
        self.name = name
        self.kind = 'oidc' if name == 'control' else name
        self.member = member
        self.uid = None
        self.admin = admin
        self.org = org
        self.resource = 'ldap' if self.kind in DIRECTORIES else self.kind
        self.connections = org + '/login-connections'
        self.configure()
        self.register()

    def configure(self):
        kind = self.kind
        data = dict(displayName='Fixture ' + self.name)
        if kind == 'oidc':
            data.update(issuer=ISSUER, clientId=self.name)
        elif kind != 'saml':
            data['configuration'] = settings(kind)
        path = self.connections + ('' if kind == 'oidc' else '/' + self.resource)
        draft = self.admin.api(A, 'POST', path, data)
        self.id = draft['id']
        self.path = self.connections + '/' + self.id
        self.handle = next(row['publicHandle'] for row in self.admin.api(B, 'GET', self.connections)['items']
                           if row['id'] == self.id)
        if kind == 'saml':
            revision = provider.saml_revision(draft['latestRevision']['id'])
            draft = self.admin.api(B, 'POST', self.path + '/saml-revisions', revision)
            assert draft['samlAcsUrl'] == BASE + ENTERPRISE + '/saml/' + self.handle + '/acs'
            assert draft['samlSpEntityId'] == BASE + '/saml/sp/' + self.handle
        if kind not in ('cas', *SIGNED_POST):
            draft = self.admin.api(B, 'POST', self.path + '/revisions/' + draft['latestRevision']['id'] + '/secret',
                                   dict(clientSecret=SECRET))
        self.revision = draft['latestRevision']['id']
        self.version_path = self.path + '/revisions/' + self.revision
        if kind not in SIGNED_POST:
            probe = self.admin.api(A, 'POST', self.version_path + '/test')
            assert probe['success'], f'{kind} connection probe: {probe.get("failureReason")}'
        if kind in (*WORKPLACE, *SIGNED_POST):
            self.roundtrip(self.admin, A, B, trial=True)
            self.admin.me(B, OWNER)
        active = self.admin.api(A, 'POST', self.version_path + '/activate', dict(confirmed=True))
        assert active['status'] == 'ACTIVE' and active['activeRevisionId'] == self.revision
        print(f'{self.name} connection={self.id} revision={self.revision} active')

    def register(self):
        register = self.path + '/' + self.resource + '-registrations'
        if self.kind == 'oidc':
            claim = self.admin.api(B, 'POST', self.org + '/oidc-preauthorizations', dict(
                membershipId=self.member, subject='employee-' + self.name,
                loginConnectionId=self.id, expectedActiveRevisionId=self.revision))
            assert claim['membershipId'] == self.member
        elif self.kind in DIRECTORIES:
            match = self.admin.api(A, 'POST', register + '/lookup', dict(username=self.kind, membershipId=self.member))
            self.admin.api(B, 'POST', register + '/confirm', dict(attempt=match['attempt']))
        else:
            self.admin.api(B, 'POST', register, dict(expectedRevisionId=self.revision,
                                                      subject=SUBJECT[self.kind], membershipId=self.member))

    def suspend(self, node, suspended):
        path = self.path + '/suspend' if suspended else self.version_path + '/resume'
        result = self.admin.api(node, 'POST', path, dict(confirmed=True))
        assert result['status'] == ('SUSPENDED' if suspended else 'ACTIVE')

    def login(self, start, finish):
        browser = Browser()
        self.roundtrip(browser, start, finish)
        principal = browser.api(finish, 'GET', AUTH + '/me')
        if self.uid is None:
            self.uid = principal['userId']
        assert self.uid and self.uid == principal['userId'] and self.uid != OWNER
        browser.me(start, self.uid)
        self.membership('ACTIVE')
        print(f'{self.name} {start}->{finish} user={self.uid} member={self.member} me=200/200')
        return browser

    def membership(self, status):
        rows = self.admin.api(A, 'GET', self.org + '/members?size=100')['items']
        matches = [row for row in rows if row['id'] == self.member or row.get('userId') == self.uid]
        assert len(matches) == 1 and matches[0]['id'] == self.member
        assert matches[0]['status'] == status and matches[0]['userId'] == self.uid

    def roundtrip(self, browser, start, finish, trial=False):
        kind = self.kind
        if kind in DIRECTORIES:
            browser.api(start, 'POST', ENTERPRISE + '/ldap/' + self.handle + '/login',
                        dict(username=kind, password=SECRET, returnTo='/dashboard'))
            return
        prefix = '/' + kind if kind in ('cas', *SIGNED_POST) else ''
        root = ENTERPRISE + prefix + '/' + self.handle
        if trial and kind in SIGNED_POST:
            path = self.org + '/' + kind + '-connections/' + self.id + '/trial'
            auth = browser.api(start, 'POST', path, dict(revision=self.revision, returnTo='/dashboard/organizations'))
            target = urlsplit(auth['authorizationUrl'])
        elif trial:
            target = redirect(browser, start, self.path + '/' + kind + '-trial?revisionId=' + self.revision)
        else:
            target = redirect(browser, start, root + '/start?returnTo=/dashboard')
        expected_host = {'dingtalk': 'login.dingtalk.com', 'wecom': 'login.work.weixin.qq.com'}.get(kind, 'idp.test')
        assert target.scheme == 'https' and target.hostname == expected_host, f'{kind} authorization redirect'
        # No browser traffic leaves the internal network. Validate form destinations before following them.
        conn = HTTPSConnection('idp.test', context=ssl.create_default_context(cafile='/idp.crt'), timeout=5)
        try:
            conn.request('GET', target.path + '?' + target.query)
            response = conn.getresponse()
            if kind in SIGNED_POST:
                assert response.status == 200
                form = ET.fromstring(response.read()).find('.//form')
                assert form.attrib['method'] == 'post'
                destination = root + ('/acs' if kind == 'saml' else '/callback')
                assert form.attrib['action'] == BASE + destination
                fields = {item.attrib['name']: item.attrib['value'] for item in form.findall('input')}
            else:
                assert response.status == 302
                callback = urlsplit(response.headers['Location'])
        finally:
            conn.close()
        if kind in SIGNED_POST:
            confirmation = redirect(browser, finish, destination, fields)
        else:
            assert callback.scheme == 'https' and callback.netloc == 'hub.test' and callback.path == root + '/callback'
            confirmation = redirect(browser, finish, callback.path + '?' + callback.query)
            if trial:
                assert dict(parse_qsl(confirmation.query))[kind + 'Trial'] == 'passed'
                return
        assert confirmation.path == '/login/organization-confirmation', f'{kind}: callback rejected'
        attempt = dict(parse_qsl(confirmation.query))['attempt']
        if kind in SIGNED_POST:
            preview = ENTERPRISE + prefix + '/confirmations/' + attempt
            action = '/accept'
        else:
            preview = ENTERPRISE + '/confirmation/' + attempt
            action = '/continue'
        browser.api(start, 'GET', preview)
        result = browser.api(finish, 'POST', preview + action)
        if trial:
            assert dict(parse_qsl(urlsplit(result['returnTo']).query))[kind + 'Trial'] == 'passed'
