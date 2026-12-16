"""Real-service enterprise continuity checks. Run only in the private Compose project."""
import hashlib
import json
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import quote

from client import A, B, API, OWNER, Browser, guide, owner, wait_for
from login import Login

TEAMS = ('engineering', 'product', 'finance', 'shared', 'welcome')
PROTOCOLS = ('oidc', 'ldap', 'ad', 'cas', 'saml', 'feishu', 'dingtalk', 'wecom', 'gateway')
SCHEMA = 'urn:ietf:params:scim:schemas:core:2.0:'
PATCH = 'urn:ietf:params:scim:api:messages:2.0:PatchOp'
NAMESPACES = API + '/namespaces'


def bootstrap():
    wait_for(A)
    admin = owner()
    org = admin.api(A, 'POST', API + '/admin/organizations', dict(slug='fixture', displayName='Fixture',
                                                               initialOwnerUserId=OWNER))['id']
    for role in ('IDENTITY_ADMIN', 'LOGIN_SECRET_ADMIN'):
        admin.api(A, 'POST', f'{API}/organizations/{org}/members/{OWNER}/roles', dict(role=role))
    print(org)


def seed():
    # Publishing and scanner timing are outside this test. Only the pre-existing file catalogue is SQL-seeded.
    wait_for(A)
    wait_for(B)
    admin = owner()
    admin.me(B, OWNER)
    print('BEGIN;')
    for team in TEAMS:
        namespace = admin.api(A, 'POST', NAMESPACES, dict(slug=team, displayName=team))
        data = guide(team)
        Path('/files', team).write_bytes(data)
        print(f"""
            INSERT INTO skill(namespace_id, slug, owner_id, display_name, visibility)
            VALUES ({int(namespace['id'])}, 'guide', '{OWNER}', 'Guide', 'NAMESPACE_ONLY') RETURNING id AS skill_id \\gset
            INSERT INTO skill_version(skill_id, version, status, published_at, file_count, total_size)
            VALUES (:skill_id, '1.0.0', 'PUBLISHED', now(), 1, {len(data)}) RETURNING id AS version_id \\gset
            UPDATE skill SET latest_version_id = :version_id WHERE id = :skill_id;
            INSERT INTO skill_file(version_id, file_path, file_size, content_type, sha256, storage_key)
            VALUES (:version_id, 'SKILL.md', {len(data)}, 'text/markdown', '{hashlib.sha256(data).hexdigest()}', '{team}');
        """)
    print('COMMIT;')


class Directory:
    def __init__(self, admin, org):
        self.org = org
        self.admin = admin
        base = org + '/directory-connections'
        source = admin.api(B, 'POST', base)
        self.id = source['id']
        self.bearer = 'Bearer ' + source['bootstrapToken']
        admin.api(A, 'POST', base + '/' + self.id + '/activate')
        self.base = base + '/' + self.id + '/scim/v2'
        self.members = {}

    def scim(self, node, method, path, body=None, *, expect=200, etag=None, auth=True):
        headers = {'Accept': 'application/scim+json', 'Content-Type': 'application/scim+json'}
        if auth:
            headers['Authorization'] = self.bearer
        if etag:
            headers['If-Match'] = etag
        # Reuse the actual administrator cookie jar, deliberately without the browser CSRF header.
        assert any(cookie.name == 'SESSION' for cookie in self.admin.jar)
        response, data = self.admin.send(node, method, self.base + path, body, expect=expect, headers=headers)
        assert not response.headers.get_all('Set-Cookie'), 'SCIM changed the browser session'
        if data:
            result = json.loads(data)
            if expect >= 400:
                assert result['status'] == str(expect)
            return result

    @staticmethod
    def profile(name):
        return dict(schemas=[SCHEMA + 'User'], externalId='staff-' + name, userName='staff-' + name,
                    displayName='Employee ' + name, active=True)

    def provision(self, name, node=A):
        row = self.scim(node, 'POST', '/Users', self.profile(name), expect=201)
        original = self.members.setdefault(name, row['id'])
        assert row['active'] and row['id'] == original
        return row['id']

    def batch(self):
        for n, name in enumerate(('oidc', 'control', 'ldap', 'ad', 'cas')):
            self.provision(name, (A, B)[n % 2])
        self.provision('oidc', B)
        rows = self.scim(B, 'GET', '/Users?count=10')
        assert rows['totalResults'] == 5 and len(set(self.members.values())) == 5
        assert {row['id'] for row in rows['Resources']} == set(self.members.values())
        path = '/Users/' + self.members['oidc']
        original = self.scim(B, 'GET', path)
        change = self.patch(False)
        self.scim(A, 'PATCH', path, change, expect=401, auth=False)
        self.scim(A, 'PATCH', path, change, expect=412, etag='W/"stale"')
        self.scim(B, 'PATCH', path, dict(schemas=[PATCH], Operations=[dict(op='replace', path='unknown', value=False)]),
                  expect=400)
        assert self.scim(A, 'GET', path) == original
        self.admin.me(A, OWNER)
        self.admin.me(B, OWNER)
        print('SCIM five unique users, replay, cookie-only 401, stale 412, invalid 400, unchanged owner and employee')

    @staticmethod
    def patch(active):
        return dict(schemas=[PATCH], Operations=[dict(op='replace', path='active', value=active)])

    def set_active(self, node, login, active):
        row = self.scim(node, 'PATCH', '/Users/' + login.member, self.patch(active))
        assert row['id'] == login.member and row['active'] is active
        login.membership('ACTIVE' if active else 'SUSPENDED')

    def group(self, team, members, group_id=None):
        body = dict(schemas=[SCHEMA + 'Group'], externalId=team, displayName=team,
                    members=[dict(value=member, type='User') for member in members])
        if group_id:
            row = self.scim(A, 'PUT', '/Groups/' + group_id, body)
        else:
            row = self.scim(B, 'POST', '/Groups', body, expect=201)
        assert {m['value'] for m in row.get('members', [])} == set(members)
        return row['id']


class Lifecycle:
    def __init__(self, org):
        self.admin = owner()
        self.org = org
        self.ns = {}
        for team in TEAMS:
            self.ns[team] = self.admin.api(B, 'GET', NAMESPACES + '/' + team)['id']
            self.admin.file(A, team, 200)
            Browser().file(B, team, (401, 403))
        self.directory = Directory(self.admin, org)
        self.directory.batch()
        self.control = self.connect('control')
        self.independent = self.control.login(A, B)
        self.manual(self.control, 'shared')
        self.check_control()

    def connect(self, name):
        print('Configuring', name)
        member = self.directory.members.get(name) or self.directory.provision(name)
        return Login(self.admin, self.org, name, member)

    def manual(self, login, team):
        self.admin.api(B, 'POST', f'{NAMESPACES}/{team}/members', dict(userId=login.uid, role='MEMBER'))

    def check_control(self):
        for node in (A, B):
            self.independent.me(node, self.control.uid)
            self.independent.file(node, 'shared', 200)
            self.independent.file(node, 'finance', 403)
        print('independent connection: both nodes me=200 shared=200 finance=403')

    def revoke(self, login, sessions, event):
        for node, session in zip((A, B), sessions, strict=True):
            status = session.snapshot().file(node, 'shared', (401, 403))
            rejected_at = datetime.now(timezone.utc).isoformat()
            session.snapshot().me(node, None)
            print(f'{login.name} {event} {node} me=401 shared={status} received={rejected_at}')
        self.check_control()

    def node_matrix(self, login):
        first = login.login(A, B)
        if login.name != 'oidc':
            self.manual(login, 'shared')
        second = login.login(B, A)
        # Leave one session untouched throughout each suspension. A rejected request can itself
        # invalidate a session, hiding a missed revocation when the connection is later restored.
        dormant = login.login(A, B)
        for session in (first, second, dormant):
            self.access(session, {'shared'}, teams=('finance', 'shared'))
        login.suspend(B, True)
        self.revoke(login, (first, second), 'connection suspended')
        login.suspend(A, False)
        self.revoke(login, (dormant, second), 'connection resumed, old sessions')
        fresh = login.login(B, A)
        other = login.login(A, B)
        dormant = login.login(B, A)
        for session in (fresh, other, dormant):
            self.access(session, {'shared'}, teams=('finance', 'shared'))
        self.directory.set_active(A, login, False)
        self.revoke(login, (fresh, other), 'member suspended')
        self.directory.set_active(B, login, True)
        self.revoke(login, (fresh, dormant), 'member restored, old sessions')
        recovered = login.login(A, B)
        self.access(recovered, {'shared'}, teams=('finance', 'shared'))
        return recovered

    def mapping(self, team, group):
        base = self.org + '/namespace-entitlements'
        mapping = self.admin.api(A, 'POST', base, dict(connectionId=self.directory.id, externalGroupId=group,
                                                      namespaceId=self.ns[team], namespaceRole='MEMBER'))
        return base + '/' + mapping['id']

    def apply(self, mapping, expected_action, role='MEMBER', before=None):
        preview = self.admin.api(A, 'POST', mapping + '/preview')
        assert preview['status'] == 'PREVIEWED'
        change, = preview['changes']
        assert change['action'] == expected_action and change['namespaceRole'] == role
        assert change.get('membershipId') == self.employee.member or (
            self.employee.uid and change.get('userId') == self.employee.uid)
        if before:
            before()
        run = self.admin.api(B, 'POST', mapping + '/runs/' + preview['id'] + '/apply')
        assert run['status'] == 'APPLIED' and run['changes'] == preview['changes']
        print(f'mapping={mapping.split("/")[-1]} run={run["id"]} action={expected_action} role={role} applied')

    @staticmethod
    def access(browser, allowed, teams=TEAMS):
        for node in (A, B):
            statuses = {team: browser.file(node, team, 200 if team in allowed else 403) for team in teams}
            print(node, ' '.join(f'{team}={status}' for team, status in statuses.items()))

    def manage(self, browser, allowed):
        path = NAMESPACES + '/product'
        before = self.admin.api(B, 'GET', path)['displayName']
        name = 'Product Managed' if allowed else 'Unauthorized'
        browser.api(A, 'PUT', path, dict(slug='product', displayName=name), expect=200 if allowed else 403)
        assert self.admin.api(B, 'GET', path)['displayName'] == (name if allowed else before)
        print('product administration', 200 if allowed else 403)

    def handover(self, team, sender, recipient, user):
        skill = self.admin.api(A, 'GET', f'{API}/skills/{team}/guide')
        path = f'{API}/skills/{skill["id"]}/handover-requests'
        request = sender.api(A, 'POST', path, dict(kind='VOLUNTARY', toUserId=user))
        assert request['status'] == 'PENDING'
        accepted = recipient.api(B, 'POST', f'{API}/handover-requests/{request["id"]}/accept')
        assert accepted['status'] == 'ACCEPTED' and accepted['toUserId'] == user
        print(f'{team} guide handed over to {user}')
        return f'{API}/skills/{skill["id"]}/handover-capabilities'

    def grant(self, expected):
        path = self.policy + '/grants?userId=' + quote(self.employee.uid)
        end = time.monotonic() + 30
        while True:
            grants = self.admin.api(B, 'GET', path)['items']
            if grants or time.monotonic() >= end:
                break
            time.sleep(0.3)
        grant, = grants
        assert grant['userId'] == self.employee.uid and grant['namespaceId'] == self.ns['welcome']
        assert grant['status'] == expected and grant['origin'] == 'AUTOMATIC'
        print(f'automatic welcome grant={grant["id"]} status={expected}')
        return grant['id']

    def career(self):
        self.employee = employee = self.connect('oidc')
        policies = self.org + '/namespace-enrollment/policies'
        policy = self.admin.api(A, 'POST', policies, dict(audience='ORGANIZATION', targetNamespaceIds=[self.ns['welcome']]))
        self.policy = policies + '/' + str(policy['id'])
        self.admin.api(B, 'POST', self.policy + '/enable', dict(version=policy['version']))
        eng = self.directory.group('engineering', [employee.member])
        engineering = self.mapping('engineering', 'engineering')
        self.apply(engineering, 'ADD')
        first = employee.login(A, B)
        original_grant = self.grant('EFFECTIVE')
        self.access(first, {'engineering', 'welcome'})
        repeat = employee.login(B, A)
        token = Browser(repeat.api(B, 'POST', API + '/tokens', dict(name='file-check', scopes=['skill:read']))['token'])
        self.manual(employee, 'shared')
        # Even the responsible maintainer must lose file access when leaving engineering.
        self.handover('engineering', self.admin, first, employee.uid)
        overlap = self.mapping('shared', 'engineering')
        self.apply(overlap, 'ADD')
        initial = {'engineering', 'welcome', 'shared'}
        for session in (first, repeat, token):
            self.access(session, initial)
        self.directory.group('engineering', [], eng)
        product_group = self.directory.group('product', [employee.member])
        product = self.mapping('product', 'product')
        self.apply(engineering, 'REMOVE', before=lambda: self.access(first, initial))
        self.apply(overlap, 'REMOVE')
        self.apply(product, 'ADD', before=lambda: self.access(first, {'welcome', 'shared'}))
        transferred = {'product', 'welcome', 'shared'}
        for session in (first, repeat, token):
            self.access(session, transferred)
        self.manage(first, False)
        for role in ('ADMIN', 'MEMBER'):
            self.admin.api(A, 'PUT', product, dict(namespaceId=self.ns['product'], namespaceRole=role))
            self.apply(product, 'ADD', role)
            self.manage(first, role == 'ADMIN')
            self.access(first, transferred)
        restored = self.node_matrix(employee)
        assert self.grant('EFFECTIVE') == original_grant
        self.access(restored, transferred)
        self.handover('product', self.admin, restored, employee.uid)
        rights = self.handover('product', restored, self.admin, OWNER)
        second = employee.login(A, B)
        dormant = employee.login(B, A)
        self.directory.scim(B, 'DELETE', '/Users/' + employee.member, expect=204)
        detail = self.admin.api(A, 'GET', self.org + '/directory-employees/' + employee.member)
        assert detail['membershipId'] == employee.member and detail['membershipStatus'] == 'DEPROVISIONED'
        self.revoke(employee, (restored, second), 'departed')
        self.apply(product, 'REMOVE')
        assert self.grant('REVOKED') == original_grant
        self.access(token, {'shared'})
        self.directory.provision('oidc', B)
        self.revoke(employee, (dormant, restored), 'rehired, old sessions')
        rehired = employee.login(B, A)
        self.access(rehired, {'shared'})
        self.directory.group('product', [employee.member], product_group)
        self.apply(product, 'ADD', before=lambda: self.access(rehired, {'shared'}))
        self.access(rehired, {'shared', 'product'})
        self.access(token, {'shared', 'product'})
        assert 'VOLUNTARY' not in rehired.api(B, 'GET', rights)['kinds']
        assert 'VOLUNTARY' in self.admin.api(A, 'GET', rights)['kinds']
        self.manage(rehired, False)
        assert self.grant('REVOKED') == original_grant


def check(org, protocols):
    if not __debug__:
        raise RuntimeError('Assertions must be enabled')
    suite = Lifecycle(API + '/organizations/' + org)
    failures = []
    for protocol in protocols or PROTOCOLS:
        if protocol not in PROTOCOLS:
            raise ValueError('Unknown protocol')
        # Protocols have independent connections and members. Preserve all failures from the
        # same candidate without paying the two-node startup cost for every adapter.
        try:
            if protocol == 'oidc':
                suite.career()
            else:
                suite.node_matrix(suite.connect(protocol))
        except (AssertionError, KeyError, ValueError) as error:
            error.add_note(f'Protocol: {protocol}')
            failures.append(error)
            print('FAIL', protocol)
        else:
            print('PASS', protocol)
    if failures:
        raise ExceptionGroup('Enterprise identity checks failed', failures)


if __name__ == '__main__':
    if sys.argv[1] == 'bootstrap':
        bootstrap()
    elif sys.argv[1] == 'seed':
        seed()
    else:
        check(sys.argv[2], sys.argv[3:])
