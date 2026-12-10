# Feishu organization login validation

## 2026-12-10 local reference run

Environment: local backend with PostgreSQL 16 and Redis, Vite web on a TLS loopback proxy, and a protocol-compatible Feishu reference service. Identity core mode `ACTIVE`, enterprise rollout enabled for the pilot organization, and a per-run secret-envelope key.

Observed through the browser (ego):

1. Administrator created a Feishu connection with app id, tenant allow-list, and reference endpoints; wrote the app secret; credential test passed.
2. Live trial passed and recorded a masked `open_id`; the connection was activated as revision 2.
3. The administrator registered `ou_feishu_pilot_001` against a new employee membership; the registration showed as claimed after first login.
4. An anonymous employee discovered `feishu-pilot` by short name, chose the Feishu option, completed the reference-provider authorization, reviewed the confirmation page (`Feishu Pilot`, `Feishu Pilot User`), and continued into an authenticated session.
5. The employee session listed `Feishu Pilot` under `我的组织`; the session origin guard accepted the Feishu provider.

## Automated checks

- `FeishuLoginStartServiceTest` and `FeishuLoginCallbackServiceTest` cover start/trial transaction, callback assertion, tenant rejection, and masked trial recording.
- `EnterpriseLoginCallbackServiceTest` covers the Feishu active-revision gate and Feishu session-origin recording.
- `IdentitySessionOriginGuardTest` covers origin enforcement.
- `OrganizationFeishuMigrationTest` covers pre-existing revisions and allows a secret-less Feishu draft after V154 while requiring a secret for tested/active flow.
- `EnterpriseConnectionControllerIntegrationTest` and `EnterpriseLoginConfirmationControllerTest` pass.
- Frontend typecheck and the organization/confirmation Vitest suites pass.

## Not yet covered

- Existing-account self-service binding with local-password or original-OIDC reauthentication.
- Exhaustive Redis concurrency cases (two tabs, cross-browser, expiry) in the browser.
- Real Feishu tenant credentials; the run above is a reference-service acceptance, not a production-vendor acceptance.
- Post-merge multi-node revocation rehearsal.
