# Enterprise sign-in guide

This page is for organization administrators and employees: which enterprise sign-in to choose, which switches the platform needs, where to click in the console, how employees sign in, and what to check first when it fails. Deployment variables, the secret envelope, and the full rollback procedure are in [Deploy with Docker](./deployment.html), section 8.

Every enterprise protocol is disabled by default. While disabled, the login page only shows local accounts and the public OAuth2 entries the instance already configures; existing accounts, permissions, and skill access are unchanged.

## Choose a protocol

| Identity source | Choose | What the other side must do |
| --- | --- | --- |
| Standard OIDC: Keycloak, Casdoor, Okta, Azure AD | Organization OIDC | Register the callback and provide a client secret |
| A Feishu custom app | Organization Feishu | Register the callback, enable sign-in scopes, provide App ID / Secret |
| A DingTalk internal enterprise app | Organization DingTalk | Register the callback in the DingTalk developer console, enable contact user info read permission, provide AppKey / AppSecret |
| An internal WeCom app | WeCom QR sign-in | Configure CorpId, numeric AgentId, trusted domain, trusted IPs and app visibility |
| OpenLDAP, Windows AD or authentik LDAP Outpost | Organization LDAP / AD | Provide a read-only bind account, user search base and approved directory URL |
| Apereo CAS or Casdoor in CAS mode | Organization CAS | Register the connection-specific callback in the Service Registry |
| An IdP that only speaks SAML 2.0 | Organization SAML | Exchange metadata, approve signing certificates, run a trial sign-in |

Prefer OIDC when the IdP supports it: it needs only a discovery document, JWKS, and one authorization-code callback. Use SAML only when the IdP has no OIDC support; it carries the highest configuration and certificate-rotation cost.

## Platform preparation

All protocols share one identity core, organization allowlist, and secret envelope. Configure them before creating any connection.

```dotenv
# 1. Identity core and allowed organizations (organization IDs, not slugs)
SKILLHUB_IDENTITY_CORE_MODE=ACTIVE
SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST=acme-organization-id

# 2. Key envelope for connection secrets (required by SAML and Feishu)
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_ACTIVE_KEY_ID=2026-12
SKILLHUB_ENTERPRISE_SECRET_ENVELOPE_KEYS=2026-12:<base64-32-bytes>

# 3. Public base URL and callback prefix; match the Web prefix on a sub-path deployment
SKILLHUB_PUBLIC_BASE_URL=https://skills.example.com/skillhub
SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI=https://skills.example.com/skillhub
SESSION_COOKIE_SECURE=true
```

Generate each envelope value with `openssl rand -base64 32`; every `id:Base64` entry must decode to 32 bytes. Keep an old key until nothing still encrypted with it remains.

Then enable only the protocols you need. The organization allowlist always uses organization IDs; each protocol allowlist uses organization slugs, so fill both:

| Protocol | Backend switches | Organization allowlist (slugs) |
| --- | --- | --- |
| OIDC | `SKILLHUB_ENTERPRISE_OIDC_ENABLED`, `SKILLHUB_ENTERPRISE_OIDC_LOGIN_ENABLED` | `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` |
| Feishu | Same as OIDC; tenant allowlist lives in the connection | Same as OIDC |
| DingTalk | Same as OIDC; reuses enterprise OIDC login switches, allowlist, and callback prefix | Same as OIDC |
| WeCom | `SKILLHUB_ENTERPRISE_OIDC_ENABLED`, `SKILLHUB_ENTERPRISE_WECOM_LOGIN_ENABLED` | `SKILLHUB_ENTERPRISE_ORGANIZATION_ALLOWLIST` |
| LDAP / AD | `SKILLHUB_AUTH_ENTERPRISE_LDAP_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_LDAP_ALLOWED_ORGANIZATIONS` |
| CAS | `SKILLHUB_AUTH_ENTERPRISE_CAS_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_CAS_ALLOWED_ORGANIZATIONS` |
| SAML | `SKILLHUB_AUTH_ENTERPRISE_SAML_ENABLED` | `SKILLHUB_AUTH_ENTERPRISE_SAML_ALLOWED_ORGANIZATIONS` |

The Web side needs `SKILLHUB_WEB_AUTH_ENTERPRISE_OIDC_ENABLED`, `SKILLHUB_WEB_AUTH_ENTERPRISE_LDAP_ENABLED`, `SKILLHUB_WEB_AUTH_ENTERPRISE_CAS_ENABLED`, and `SKILLHUB_WEB_AUTH_ENTERPRISE_SAML_ENABLED` to render the matching entries.

**LDAP sign-in with release Compose.** Complete the shared settings above first. If `server.environment` in `compose.release.yml` omits the two LDAP sign-in variables in the table, setting them in `.env` alone will not pass them to the server. Save this override as `compose.ldap.yml`, replacing `acme` with the approved organization slug. Set the Web flag separately.

```yaml
services:
  server:
    environment:
      SKILLHUB_AUTH_ENTERPRISE_LDAP_ENABLED: "true"
      SKILLHUB_AUTH_ENTERPRISE_LDAP_ALLOWED_ORGANIZATIONS: "acme"
  web:
    environment:
      SKILLHUB_WEB_AUTH_ENTERPRISE_LDAP_ENABLED: "true"
```

With the same environment file and project options as your deployment, run `docker compose -f compose.release.yml -f compose.ldap.yml config --quiet` to validate the merged configuration syntax. Keep both `-f` arguments when updating the services. Check `runtime-config.js` at the public entry point, then probe, activate and test the connection as described below.

## Administrator: five console steps

Open **Organizations → select organization → Enterprise identity**, or `/dashboard/organizations/{organizationId}?section=identity`.

1. **Check the overview.** The enterprise overview shows which protocols are available, whether a revision is active, the last probe result, and the last sign-in. A protocol that does not appear means its environment variables are still missing.
2. **Create a draft.** Pick the protocol and enter the approved identity domain or endpoint. For LDAP, select the directory type and user search base. Drafts do not affect employee sign-in.
3. **Enter the secret.** The key administrator enters the client secret, App Secret, or directory bind password. Secrets are stored encrypted and never returned to the page.
4. **Probe.** A probe really calls upstream: OIDC reads discovery and JWKS, Feishu exchanges a token and fetches user info, LDAP verifies TLS, the bind account, and the search base, CAS verifies the endpoint and its rejection response, SAML verifies metadata, certificates, and ACS. A passing probe only proves the configuration works; the real sign-in decides.
5. **Activate and trial.** Activate the revision, run one real sign-in with a synthetic employee, then confirm the "last successful sign-in for the active revision" time in the overview. Only then hand out the organization link.

After a successful LDAP probe, enter one complete employee login name on that revision to check for a unique user and a valid stable identifier. This requires no employee password and creates no registration or binding. For zero results, check the search base, login attribute and service account visibility. For multiple results, narrow the search base. Ask the directory administrator to check any invalid identifier mapping.

authentik requires both checks before activation. Use the full user search base, for example `ou=users,dc=example,dc=org` with your provider’s Base DN as the suffix. Employees sign in with `cn` and the built-in `uid` identifies the account. Repeat the employee check after each new connection probe. Employee checks are optional for OpenLDAP and AD. To change directory types after activation, create a new connection and register or link each employee again.

To resume a suspended authentik connection, open the revision that was in use before suspension. If both checks still pass, select **Resume**. If a result is missing or a check failed, test the connection and check an employee on that revision before resuming. If the directory target is no longer approved, ask the deployment administrator to verify the identity domain, directory type and address. Repeat both checks after approval.

What to register on the other side:

| Protocol | Register with the IdP / directory | Key checks |
| --- | --- | --- |
| OIDC | Callback `/api/v1/auth/enterprise/{publicHandle}/callback`; Authorization Code with PKCE | issuer, audience, JWKS, stable `sub` |
| Feishu | The same callback; scopes such as `contact:user.base:readonly` | `tenant_key` matches, `open_id` present |
| DingTalk | The same callback; request member read and contact user info read (`Contact.User.Read`) permissions | `unionId` only, `getbyunionid` confirms an internal enterprise employee; email and mobile stay unverified |
| WeCom | Enable internal app QR sign-in and member lookup | Pre-register the internal `UserId`. A visitor `OpenId` is ineligible |
| LDAP / AD | A read-only bind account; LDAPS or enforced StartTLS | certificate chain, hostname, search base, unique result |
| CAS | Connection-specific callback in the Service Registry, allowing a SkillHub `state` | principal or one immutable attribute, stable and non-reusable |
| SAML | SP metadata: Entity ID, ACS, signing certificate | exact ACS, signature algorithm, persistent NameID |

SAML specifics: SkillHub generates the SP signing certificate (RSA 3072, 730 days); the IdP must sign with at least 2048-bit RSA. When the IdP rotates certificates, first publish metadata carrying both old and new certificates, approve both fingerprints, run a trial, then narrow to the new one. Protocol validation allows a 5-minute maximum age and 60-second clock skew, so keep the IdP, Redis, and every application node in sync.

### Organization DingTalk sign-in essentials

DingTalk sign-in targets internal enterprise apps and reuses the enterprise OIDC login switches, organization allowlist, identity core, and secret envelope. It adds no separate switch and does not use the public DingTalk `OAUTH2_DINGTALK_*` settings. An administrator creates a DingTalk connection in the organization enterprise identity page with an `appKey`; a secret administrator enters the `appSecret`. The authorization, token, user-info, enterprise-token, and `topapi/user/getbyunionid` endpoints default to the official DingTalk services; private gateways or the local reference service may override them with HTTPS (HTTP only for loopback test addresses).

Register the connection callback under `SKILLHUB_ENTERPRISE_OIDC_CALLBACK_BASE_URI` (including a Web sub-path) in the DingTalk developer console security settings, and request member read plus `Contact.User.Read` contact user info permission. The browser authorization request uses `scope=openid` and `prompt=consent`. After the callback, SkillHub exchanges the authorization code for a user token, reads `unionId`, then obtains an enterprise access token with the app credentials and calls the membership query to confirm the contact is an internal enterprise employee (`contact_type` 0). `unionId` is the only stable subject; `openId` and `userId` are never used as a fallback. Email and mobile stay unverified and never merge or take over accounts. First sign-in still requires an administrator to pre-register the `unionId`; an existing account must prove local password or original organization OIDC freshly and confirm explicitly. The enterprise access token is cached shortly in process memory per connection revision only; it is never persisted or written to logs, audit, or pages.

Before enabling it, run one live trial with the reference service or a real internal enterprise app and verify first sign-in, repeated sign-in, account binding, pause/resume, local sign-out, and multi-node revocation. Real enterprise acceptance requires the enterprise administrator's registered `appKey`/`appSecret` and actual enterprise members; a reference service or protocol fixture proves the protocol path only and is not real-enterprise acceptance.

## LDAP and AD directory sync

Open the organization’s identity settings and choose a directory source. An organization can keep OIDC for sign-in while using LDAP for its roster. Enabling reads does not publish an LDAP sign-in option.

1. The identity administrator selects an approved profile, people base, read account DN and fields. Add a group base and direct membership attribute only when needed. A secret administrator enters the independent read password.
2. Enter a complete employee login name to check connectivity, stable identity and paging. For an empty directory, leave the name blank to check the search scope. Verify an employee before activation. If the directory omits the membership attribute, SkillHub cannot distinguish an empty group from restricted access and stops the scan. New sources can explicitly omit groups. Repair group reads before resuming an existing group source.
3. Activate and preview. Confirm only the intended rows and their dependencies within 15 minutes. If a scope changes or becomes empty, check visibility, approve the scope separately and scan again. Missing people are never automatically suspended.
4. New members await first sign-in. An exact existing binding can supply group membership without transferring ownership. Batch registration requires an approved active LDAP sign-in connection in the same identity domain. Review and confirm the roster separately. Employees authenticate and confirm personally. Existing users link their own accounts without email-based merging.
5. Review and apply team mappings separately, including after a transfer. Verify actual file access. Pausing a source stops reconciliation. For urgent departures suspend the member and check independent grants, tokens and other sources. Optional automatic suspension applies only to managed members whose explicit disable signal survives a second full read. After manual restoration review registration and grants again.

## Employee: how sign-in actually works

1. **Open the organization link.** It contains only the public organization slug and re-reads the available options on each visit, so switching protocols or pausing a connection needs no new link.
2. **Or enter a work email on the login page.** When an organization enables email discovery, `name@example.com` lists matching organizations and their sign-in options; only the domain leaves the browser, never the full address.
3. **Pick an option and authenticate.** For DingTalk, start from the organization entry. The public DingTalk button signs you into a platform account only. For WeCom, scan with your company account. After authentication, return to SkillHub.
4. **Press "Continue".** Even with an existing IdP session, the SkillHub session is created only after that explicit confirmation. "Use another account" forces a fresh IdP authentication.
5. **Start from a private skill if that is where you were.** The skill page offers sign-in and returns to the same resource; access is re-checked against that resource afterwards.
6. **Link an existing account.** An employee with a local account uses **My organizations → Link enterprise account**, proves it with the local password or a fresh organization OIDC authentication, and confirms. No directory password is shared with administrators.

Two common misunderstandings: being discoverable by email does not grant access, and a successful sign-in does not by itself open a skill. Membership state, namespace roles, and resource visibility still decide.

## Default team enrollment (optional)

`SKILLHUB_NAMESPACE_ENROLLMENT_ENABLED` is off by default and never enrolls existing accounts on upgrade. Create a policy under the organization's **Default team namespace enrollment**: choose the team namespaces, the audience (organization members, selected external identity sources, or all accounts), and enable it. New accounts then join on first activation or first qualifying enterprise binding, always as `MEMBER`. LDAP / AD sign-in and binding do not trigger default enrollment; use directory group mappings or manual grants instead.

Preview existing accounts before confirming. A preview expires after 30 minutes, and unconfirmed previews and their details are purged after 24 hours. Manual, directory, and default-enrollment grants keep separate sources; suspending a member, a departure, rebinding, or removing a policy target revokes only the affected source. To replace a policy, create a successor and backfill instead of editing the old scope.

## Enforced enterprise login and temporary setup links

- **Enforced enterprise login**: After an organization administrator enables it in Identity & sign-in, members accessing organization APIs must use a session created by an active enterprise connection of that organization. Local passwords, public OAuth and other organization sessions are rejected. Enabling requires at least one active connection, a passed probe and a live trial on the active revision, and the administrator must verify the current session with enterprise login. Enforcement does not change member roles or Namespace permissions.
- **Automatic and emergency suspension**: In the enforced state, activating a new revision, pausing, resuming or disabling a connection automatically suspends the policy and falls back to optional login; it is never automatically re-enabled. A platform `SUPER_ADMIN` can emergency-suspend or restore optional login with a reason on the Organization login emergency suspension page. All actions are audited.
- **Machine credential boundary**: API tokens, CLI and service credentials are not covered by browser enterprise login enforcement. Review and revoke unneeded credentials separately; the UI and audit do not claim a machine-credential policy.
- **Temporary setup links**: Organization administrators can create time-limited, organization-scoped links for domain verification, enterprise login configuration, write-only connection secrets, directory reads and reserved directory secret writes. Only one active link exists per organization and scope; only a SHA-256 digest is stored, the full link is shown once, and links support expiry, revocation and one-time exchange for a scoped session.
- **Setup link boundary**: The setup workspace can read directory sources, create and verify domains, create and probe an OIDC draft and write a secret. It cannot activate connections, enable or disable enforcement, manage members or roles, read existing secrets, access audit history or reach another organization. The token is submitted only on exchange and then removed from the address bar; the setup session becomes invalid when the link expires or is revoked.

## Acceptance checklist

Complete these before widening the pilot:

- [ ] `make validate-release-config` passes and every instance has the same environment.
- [ ] The external HTTPS entry serves the expected Web switches and callback prefix.
- [ ] Each protocol completes a first sign-in with a synthetic employee; account, membership, and session user ID are as expected.
- [ ] Signing out and back in keeps the same account; repeated sign-ins never create a second one.
- [ ] Renaming or moving a directory DN still matches the original account.
- [ ] Suspending a member or connection blocks new sign-ins and invalidates existing protected requests as intended.
- [ ] Accounts outside the allowed organizations see no entry and cannot use one.
- [ ] A private-skill sign-in returns to the original resource; a cancelled confirmation can be retried in the same tab.
- [ ] Local or public-OAuth sessions are rejected on an enforced organization API and redirected to enterprise login with a safe return target.
- [ ] Changing a connection revision, pausing or disabling an active connection auto-suspends enforcement without automatic re-enable; platform administrators can emergency-suspend and restore with a reason.
- [ ] A setup link shows its full URL once; expired, revoked, replayed and cross-organization use are rejected, and it cannot activate connections or read existing secrets.
- [ ] Audit and logs locate the event by organization, connection, and request ID without exposing secrets, codes, assertions, or full identity claims.

## Troubleshooting order

Work through configuration, service health, upstream round-trip, then session and revocation. Do not start with a restart.

| Symptom | Check first |
| --- | --- |
| No enterprise entry on the login page | Backend sign-in switches, Web runtime switches, organization allowlist, `runtime-config.js` |
| Entry exists but shows no usable method | Connection active, organization slug in the protocol allowlist, connection not paused |
| Email discovery returns nothing | Domain verified and discovery enabled, organization allowlisted, rate limit hit (anonymous default 20 per 60 seconds) |
| Callback returns 404 / 405 | External host, port, path prefix, and the exact callback registered at the IdP |
| Confirmation page errors or loops | Browser session, Redis, node clocks, expired confirmation transaction |
| SAML signature failure | Certificate fingerprint, validity, issuer, audience, exact ACS |
| Directory sign-in failure | TLS and hostname, bind account, search base, unique result |
| Signed in but a skill will not open | Membership state, directory groups, applied namespace mapping, revoked source |

**Audit diagnostics** on the connection expands events by action, result, category, revision, and request correlation, and returns only redacted data. For deeper investigation, correlate server logs by organization, connection, and request ID.

## Stop and roll back

- **Immediate stop**: pause a single connection, or remove the organization from the allowlist and roll out the change. Turn a protocol switch off only for a global stop.
- **Revoke**: suspend members, revoke bindings, or withdraw directory grants by source. Disabling an email domain releases ownership only; it does not revoke sessions or skill permissions.
- **Image rollback**: isolate traffic and pause connections first, then confirm the old version can read the migrated tables and session records. Database migrations cannot be rolled back by swapping images; restoring a backup follows the release procedure.
- **Key envelope**: keep old keys until no connection revision still needs them. Losing a key makes the corresponding SAML signing key and connection secret unrecoverable.

## Related pages

- [Deploy with Docker](./deployment.html): full variable table, key envelope, migration, and rollback details.
- [Deploy on Kubernetes](./kubernetes.html): Helm `server.enterpriseOidc` / `enterpriseCas` / `enterpriseSaml` and Kustomize settings.
- [Manage namespaces](./namespace.html): members, roles, and resource visibility.
- [Accounts and access tokens](./account-access.html): local sign-in, CLI authorization, and password reset.
