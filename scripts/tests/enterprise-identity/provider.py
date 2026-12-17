"""Local protocol peers. The application still exchanges codes and verifies signatures over TLS."""
import base64
import hashlib
import html
import json
import os
import re
import secrets
import ssl
import subprocess
import time
import zlib
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qsl, urlencode, urlsplit
from xml.etree import ElementTree as ET

ISSUER = os.environ.get('IDENTITY_ISSUER', 'https://idp.test')
BASE = os.environ.get('IDENTITY_PUBLIC_BASE', 'https://hub.test')
CALLBACK = re.escape(BASE) + r'/api/v1/auth/enterprise/'
SECRET = os.environ['CLIENT_SECRET']
CORP = 'corp-fixture'
APP = 'fixture-app'
AGENT = '1000001'
SUBJECT = {'feishu': 'ou_fixture', 'dingtalk': 'union-fixture', 'wecom': 'employee-wecom',
           'cas': 'employee-cas', 'saml': 'employee-saml', 'gateway': 'employee-gateway'}


def openssl(*args, data=b''):
    return subprocess.check_output(['openssl', *args], input=data)


def b64(data):
    return base64.b64encode(data).decode()


def url64(data):
    return base64.urlsafe_b64encode(data).decode().rstrip('=')


def sign(data):
    return openssl('dgst', '-sha256', '-sign', '/idp.key', data=data)


def jwt(audience, subject, nonce):
    now = int(time.time())
    claims = dict(iss=ISSUER, aud=audience, sub=subject, name=subject, iat=now, exp=now + 90,
                  nonce=nonce, jti=secrets.token_hex(16))
    header = {'alg': 'RS256', 'kid': 'fixture', 'typ': 'JWT'}
    payload = '.'.join(url64(json.dumps(part).encode()) for part in (header, claims))
    return payload + '.' + url64(sign(payload.encode()))


def timestamp(offset):
    return time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(time.time() + offset))


def gateway_settings():
    key = openssl('pkey', '-in', '/idp.key', '-pubout', '-outform', 'DER')
    return dict(issuer=ISSUER, loginUrl=ISSUER + '/gateway', audience='skillhub-local',
                keys=[dict(kid='fixture', publicKey=b64(key), expiresAt=timestamp(86400))])


def saml_revision(revision):
    certificate = openssl('x509', '-in', '/idp.crt', '-outform', 'DER')
    metadata = f"""<EntityDescriptor xmlns="urn:oasis:names:tc:SAML:2.0:metadata" entityID="{ISSUER}">
      <IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
        <KeyDescriptor use="signing"><KeyInfo xmlns="http://www.w3.org/2000/09/xmldsig#">
          <X509Data><X509Certificate>{b64(certificate)}</X509Certificate></X509Data>
        </KeyInfo></KeyDescriptor>
        <SingleSignOnService Binding="urn:oasis:names:tc:SAML:2.0:bindings:HTTP-Redirect" Location="{ISSUER}/saml"/>
      </IDPSSODescriptor></EntityDescriptor>"""
    return dict(expectedRevisionId=revision, metadataXml=metadata, stableSubjectConfirmed=True,
                approvedFingerprints=[hashlib.sha256(certificate).hexdigest().upper()])


def saml_form(query):
    inflater = zlib.decompressobj(-15)
    payload = inflater.decompress(base64.b64decode(query['SAMLRequest']), 65536)
    assert inflater.eof
    request = ET.fromstring(payload)
    acs = request.attrib['AssertionConsumerServiceURL']
    match = re.fullmatch(CALLBACK + r'saml/([a-zA-Z0-9_-]+)/acs', acs)
    assert match
    entity = BASE + '/saml/sp/' + match[1]
    assert request.find('{urn:oasis:names:tc:SAML:2.0:assertion}Issuer').text == entity
    req = request.attrib['ID']
    ident = '_' + secrets.token_hex(16)
    now, until = timestamp(0), timestamp(90)
    issuer = f'<s:Issuer>{ISSUER}</s:Issuer>'
    assertion = f"""<s:Assertion xmlns:s="urn:oasis:names:tc:SAML:2.0:assertion" ID="{ident}" Version="2.0" IssueInstant="{now}">{issuer}
      <s:Subject><s:NameID Format="urn:oasis:names:tc:SAML:2.0:nameid-format:persistent">{SUBJECT['saml']}</s:NameID>
        <s:SubjectConfirmation Method="urn:oasis:names:tc:SAML:2.0:cm:bearer">
          <s:SubjectConfirmationData InResponseTo="{req}" Recipient="{acs}" NotOnOrAfter="{until}"/>
        </s:SubjectConfirmation></s:Subject>
      <s:Conditions NotBefore="{timestamp(-5)}" NotOnOrAfter="{until}">
        <s:AudienceRestriction><s:Audience>{entity}</s:Audience></s:AudienceRestriction></s:Conditions>
      <s:AuthnStatement AuthnInstant="{now}"><s:AuthnContext>
        <s:AuthnContextClassRef>urn:oasis:names:tc:SAML:2.0:ac:classes:PasswordProtectedTransport</s:AuthnContextClassRef>
      </s:AuthnContext></s:AuthnStatement></s:Assertion>"""
    digest = b64(hashlib.sha256(ET.canonicalize(assertion).encode()).digest())
    ds = 'http://www.w3.org/2000/09/xmldsig#'
    exclusive = 'http://www.w3.org/2001/10/xml-exc-c14n#'
    info = f"""<ds:SignedInfo xmlns:ds="{ds}"><ds:CanonicalizationMethod Algorithm="{exclusive}"/>
      <ds:SignatureMethod Algorithm="http://www.w3.org/2001/04/xmldsig-more#rsa-sha256"/>
      <ds:Reference URI="#{ident}"><ds:Transforms><ds:Transform Algorithm="{ds}enveloped-signature"/>
      <ds:Transform Algorithm="{exclusive}"/></ds:Transforms>
      <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
      <ds:DigestValue>{digest}</ds:DigestValue></ds:Reference></ds:SignedInfo>"""
    value = b64(sign(ET.canonicalize(info).encode()))
    signature = f'<ds:Signature xmlns:ds="{ds}">{info}<ds:SignatureValue>{value}</ds:SignatureValue></ds:Signature>'
    signed = assertion.replace(issuer, issuer + signature)
    response = f"""<p:Response xmlns:p="urn:oasis:names:tc:SAML:2.0:protocol" xmlns:s="urn:oasis:names:tc:SAML:2.0:assertion"
      ID="_{secrets.token_hex(16)}" Version="2.0" IssueInstant="{now}" Destination="{acs}" InResponseTo="{req}">
      {issuer}<p:Status><p:StatusCode Value="urn:oasis:names:tc:SAML:2.0:status:Success"/></p:Status>
      {signed}</p:Response>"""
    return acs, {'SAMLResponse': b64(response.encode()), 'RelayState': query['RelayState']}


class Reference(BaseHTTPRequestHandler):
    codes = {}
    tokens = {}

    def log_message(self, *args):
        # Default access logs include query credentials.
        pass

    def reply(self, data, status=200, location=None):
        body = json.dumps(data).encode()
        self.send_response(status)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        if location:
            self.send_header('Location', location)
        self.end_headers()
        self.wfile.write(body)

    def authorize(self, path, q):
        if path in ('/saml', '/gateway'):
            if path == '/saml':
                callback, form = saml_form(q)
            else:
                callback = q['redirect_uri']
                assert re.fullmatch(CALLBACK + r'gateway/[a-zA-Z0-9_-]+/callback', callback)
                assert q['audience'] == 'skillhub-local'
                form = dict(state=q['state'], assertion=jwt(q['audience'], SUBJECT['gateway'], q['nonce']))
            fields = ''.join(f'<input type="hidden" name="{key}" value="{html.escape(value)}"/>'
                             for key, value in form.items())
            page = (f'<html><body><form method="post" action="{html.escape(callback)}">{fields}</form>'
                    '<script>document.forms[0].submit()</script></body></html>').encode()
            self.send_response(200)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('Referrer-Policy', 'origin')
            self.send_header('Content-Length', str(len(page)))
            self.end_headers()
            self.wfile.write(page)
            return
        if path == '/cas/login':
            assert re.fullmatch(CALLBACK + r'cas/[a-zA-Z0-9_-]+/callback\?state=[a-zA-Z0-9._-]+', q['service'])
            ticket = 'ST-' + secrets.token_hex(20)
            self.codes[ticket] = q['service']
            return self.reply({}, 302, q['service'] + '&ticket=' + ticket)
        assert re.fullmatch(CALLBACK + r'[a-zA-Z0-9_-]+/callback', q['redirect_uri'])
        code = secrets.token_hex(20)
        self.codes[code] = (path, q)
        field = 'authCode' if path == '/oauth2/auth' else 'code'
        redirect = q['redirect_uri'] + '?' + urlencode({'state': q['state'], field: code})
        return self.reply({}, 302, redirect)

    def issue(self, path, body):
        auth_path, q = self.codes.pop(body['code'])
        token = secrets.token_hex(20)
        if path != '/token':
            self.tokens[token] = auth_path
        if path == '/v1.0/oauth2/userAccessToken':
            assert auth_path == '/oauth2/auth' and body['clientSecret'] == SECRET
            assert body['clientId'] == APP and body['grantType'] == 'authorization_code'
            return self.reply(dict(accessToken=token, corpId=CORP, expireIn=7200))
        assert body['client_secret'] == SECRET and body['client_id'] == q['client_id']
        assert body['redirect_uri'] == q['redirect_uri'] and body['grant_type'] == 'authorization_code'
        if path == '/feishu/token':
            assert auth_path == '/feishu/authorize'
            return self.reply(dict(code=0, token_type='Bearer', access_token=token, expires_in=7200))
        assert auth_path == '/authorize' and q['code_challenge_method'] == 'S256'
        assert url64(hashlib.sha256(body['code_verifier'].encode()).digest()) == q['code_challenge']
        subject = 'employee-' + q['client_id']
        return self.reply(dict(access_token=token, token_type='Bearer', id_token=jwt(q['client_id'], subject, q['nonce'])))

    def handle_request(self, body):
        url = urlsplit(self.path)
        path, q = url.path, dict(parse_qsl(url.query))
        if path.endswith('/.well-known/openid-configuration'):
            return self.reply(dict(issuer=ISSUER, authorization_endpoint=ISSUER + '/authorize',
                                   token_endpoint=ISSUER + '/token', jwks_uri=ISSUER + '/keys',
                                   code_challenge_methods_supported=['S256']))
        if path == '/keys':
            modulus = openssl('rsa', '-in', '/idp.key', '-modulus', '-noout').decode().split('=')[1]
            return self.reply({'keys': [dict(kty='RSA', kid='fixture', use='sig', alg='RS256', e='AQAB',
                                              n=url64(bytes.fromhex(modulus)))]})
        if path in ('/authorize', '/cas/login', '/feishu/authorize', '/oauth2/auth', '/wwlogin/sso/login',
                    '/saml', '/gateway'):
            return self.authorize(path, q)
        if path == '/cas/p3/serviceValidate':
            if self.codes.pop(q.get('ticket'), None) == q['service']:
                result = {'authenticationSuccess': {'user': SUBJECT['cas'], 'attributes': {}}}
            else:
                result = {'authenticationFailure': {'code': 'INVALID_TICKET', 'description': 'No ticket'}}
            return self.reply({'serviceResponse': result})
        if path in ('/token', '/feishu/token', '/v1.0/oauth2/userAccessToken'):
            return self.issue(path, body)
        if path == '/open-apis/auth/v3/tenant_access_token/internal':
            assert body['app_secret'] == SECRET
            return self.reply(dict(code=0, tenant_access_token=secrets.token_hex(20)))
        if path == '/feishu/user':
            assert self.tokens.pop(self.headers['Authorization'].removeprefix('Bearer ')) == '/feishu/authorize'
            return self.reply(dict(code=0, data=dict(open_id=SUBJECT['feishu'], tenant_key=CORP, name='Employee Feishu')))
        if path == '/v1.0/oauth2/accessToken':
            assert body['appSecret'] == SECRET and body['appKey'] == APP
            token = secrets.token_hex(20)
            self.tokens[token] = 'dingtalk'
            return self.reply(dict(accessToken=token, expireIn=7200))
        if path == '/v1.0/contact/users/me':
            assert self.tokens.pop(self.headers['x-acs-dingtalk-access-token']) == '/oauth2/auth'
            return self.reply(dict(unionId=SUBJECT['dingtalk']))
        if path == '/topapi/user/getbyunionid':
            assert self.tokens[q['access_token']] == 'dingtalk' and body['unionid'] == SUBJECT['dingtalk']
            return self.reply(dict(errcode=0, result=dict(userid='internal-ding', contact_type=0)))
        if path == '/topapi/v2/user/get':
            assert self.tokens[q['access_token']] == 'dingtalk' and body['userid'] == 'internal-ding'
            return self.reply(dict(errcode=0, result=dict(userid='internal-ding', unionid=SUBJECT['dingtalk'], active=True)))
        if path == '/cgi-bin/gettoken':
            assert q['corpsecret'] == SECRET and q['corpid'] == CORP
            token = secrets.token_hex(20)
            self.tokens[token] = 'wecom'
            return self.reply(dict(errcode=0, access_token=token, expires_in=7200))
        if path == '/cgi-bin/agent/get':
            assert self.tokens[q['access_token']] == 'wecom' and q['agentid'] == AGENT
            return self.reply(dict(errcode=0, agentid=int(AGENT), close=0))
        if path == '/cgi-bin/auth/getuserinfo':
            assert self.tokens[q['access_token']] == 'wecom'
            assert self.codes.pop(q['code'])[0] == '/wwlogin/sso/login'
            return self.reply(dict(errcode=0, userid=SUBJECT['wecom']))
        if path == '/cgi-bin/user/get':
            assert self.tokens[q['access_token']] == 'wecom' and q['userid'] == SUBJECT['wecom']
            return self.reply(dict(errcode=0, userid=SUBJECT['wecom'], status=1))
        return self.reply({}, 404)

    def do_GET(self):
        self.handle_request(None)

    def do_POST(self):
        if self.headers.get('Transfer-Encoding', '').lower() == 'chunked':
            chunks = []
            while size := int(self.rfile.readline().split(b';')[0], 16):
                chunks.append(self.rfile.read(size))
                self.rfile.readline()
            self.rfile.readline()
            data = b''.join(chunks)
        else:
            data = self.rfile.read(int(self.headers['Content-Length']))
        if self.headers.get_content_type() == 'application/json':
            body = json.loads(data)
        else:
            body = dict(parse_qsl(data.decode()))
        self.handle_request(body)


if __name__ == '__main__':
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain('/idp.crt', '/idp.key')
    server = HTTPServer(('0.0.0.0', 443), Reference)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    server.serve_forever()
