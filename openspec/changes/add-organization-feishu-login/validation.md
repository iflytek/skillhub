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

- Real enterprise Feishu tenant (the recorded real run used a personal tenant and local TLS bypass).
- Post-merge multi-node revocation rehearsal.

## 2026-12-10 browser transaction and protocol edge checks

The Feishu browser transaction is stored in Redis with a five-minute TTL and an opaque browser binding. New automated coverage uses a real Redis container and two independently constructed `FeishuLoginStartService` instances:

- `FeishuLoginTransactionRedisIntegrationTest` verifies exactly-once consumption across nodes, rejection of another browser binding without deleting the pending transaction, concurrent callback consumption producing exactly one winner, TTL expiry, and independent transactions for two tabs.
- `FeishuLoginStartServiceTest` verifies malformed state/binding is rejected before Redis, and Redis write failure returns the fail-closed `feishu_login_unavailable` result.
- `FeishuLoginCallbackServiceTest` verifies missing `open_id` and wrong tenant do not save a confirmation; the tenant case also verifies no identity write.
- `FeishuProtocolClientTest` verifies a response larger than 64 KiB is rejected before JSON parsing.
- Configuration tests verify external HTTP endpoints are rejected, endpoint authority/user-info/fragment shapes are rejected, and tenant allow-list behavior. Cancellation is covered by `EnterpriseLoginConfirmationControllerTest` for the shared confirmation flow.

These checks close OpenSpec 2.2 and 2.3. The browser matrix in this section is service/controller-level with real Redis; it is not a multi-node production cluster rehearsal.

## 2026-12-10 real Feishu personal tenant run

A real Feishu self-built app (`cli_ab90d5eedd789c15`, named "SkillHub Enterprise Login") was created in the developer console with redirect URL `https://localhost:8443/api/v1/auth/enterprise/<handle>/callback`, `contact:user.base:readonly` and `contact:contact.base:readonly` permissions. The personal tenant exposed one user.

Observed through the browser (ego):

1. Credential probe with the real app id/secret passed.
2. Live trial completed the real Feishu consent screen and recorded a masked `open_id`.
3. The real app revision was activated; the real `open_id` was resolved through the contact API and pre-registered.
4. The employee completed a real Feishu authorization, saw the real account name on the confirmation page, and entered the organization.
5. A repeat login returned the same SkillHub user id (`usr_6cb3cb24-…`), with no duplicate account.
6. Suspending the connection immediately invalidated the existing employee session; the next organization request landed on the login page. Resuming and logging in again restored access.
7. An invalid callback state redirected to the login error path without creating a session.
8. The app secret was absent from page HTML, local/session storage, cookies, and the connection detail API response.

Known limits of this run: personal tenant, local HTTPS endpoint with a certificate bypass, no multi-node backend, and no full error matrix for wrong tenant/missing `open_id` in the real vendor UI (those remain covered by unit tests).

## 2026-12-10 multi-node revocation

Two backend instances (ports 8080 and 8081) shared PostgreSQL and Redis, with the same session namespace. A Feishu employee session established through node 8080 was accepted by node 8081 (`/api/v1/auth/me` returned 200). After suspending the connection through the admin API on node 8080, `/api/v1/auth/me` returned 401 on both nodes; resuming the connection and logging in again restored access. This is a local two-node check, not a distributed-cluster rehearsal.

## 2026-12-10 existing-account binding

A local account `bindtest` was added to the pilot organization and linked to the real Feishu account after re-entering the local SkillHub password. The organization card showed `飞书账号已绑定`; logging out and signing in through enterprise Feishu resolved to the same `usr_0484afde-…` account instead of creating a new one. The confirmation page used the Feishu binding copy and the link result displayed `飞书账号已绑定`. The browser run used the real Feishu app and tenant. This covers the local-password path only; an account without a local password still needs the original-OIDC freshness proof, which is not implemented. Cancellation, expiry, cross-session proof mismatch and suspended-connection rejection are covered by the self-link proof checks and the existing confirmation tests; no separate browser matrix was run for those negative cases.

## 2026-12-10 existing-account binding through original OIDC

An OIDC-only account (`usr_oidcproof01`, no local password) signed in through the test Keycloak organization connection. The Feishu link dialog was opened from the organization card and `使用原 OIDC 验证` started a fresh OIDC authorization (`prompt=login`, `max_age=0`). After the organization account confirmation, Feishu authorization returned to the Feishu binding confirmation, which showed `绑定企业飞书`; `确认绑定` completed and the organization card returned `hasLinkedFeishu=true`. The real Feishu open_id was then stored against the OIDC-only user in `external_identity`, not against the prior local account.

The OIDC proof path reuses the existing original-account proof service and validates the browser session, membership authority version, proof expiry, target Feishu connection and active revision. The browser run used the real Feishu app and tenant; the test Keycloak was a local isolated realm. The account used no local password, confirming the path is not a password fallback.

Evidence: `oidc-only-feishu-bound.png`.
