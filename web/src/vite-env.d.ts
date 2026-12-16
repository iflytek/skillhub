/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_AUTH_ENTERPRISE_LDAP_ENABLED?: string
  readonly VITE_AUTH_ENTERPRISE_CAS_ENABLED?: string
  readonly VITE_AUTH_ENTERPRISE_SAML_ENABLED?: string
  readonly VITE_AUTH_ENTERPRISE_GATEWAY_ENABLED?: string
}
