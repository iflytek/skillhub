export const OIDC_PROVIDER_CATALOG_VERSION = '2026-12-21'

export type OidcProviderPreset = {
  id: string
  label?: string
  labelKey?: string
  issuerTemplate: string
  lastReviewed: string
}

/**
 * Guidance only. A preset can prefill safe display fields, but every connection still
 * goes through standard server-side validation, probing and live trial before activation.
 */
export const oidcProviderPresets: readonly OidcProviderPreset[] = [
  { id: 'generic', labelKey: 'organizationConnections.providerGeneric', issuerTemplate: '', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'entra', label: 'Microsoft Entra ID', issuerTemplate: 'https://login.microsoftonline.com/<tenant-id>/v2.0', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'okta', label: 'Okta', issuerTemplate: 'https://<your-domain>.okta.com/oauth2/default', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'keycloak', label: 'Keycloak', issuerTemplate: 'https://<keycloak-host>/realms/<realm>', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'casdoor', label: 'Casdoor', issuerTemplate: '', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'authing', label: 'Authing', issuerTemplate: '', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'aliyun-idaas', label: '阿里云 IDaaS', issuerTemplate: '', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'huawei-oneaccess', label: '华为云 OneAccess', issuerTemplate: '', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
]

export type EnterpriseProviderCatalogEntry = {
  id: string
  protocol: 'OIDC' | 'SAML' | 'CAS' | 'LDAP' | 'AD' | 'FEISHU' | 'DINGTALK' | 'WECOM' | 'GATEWAY'
  label: string
  lastReviewed: string
  recommended?: boolean
}

/** Public, versioned identity-provider catalog used by setup guidance only. */
export const enterpriseProviderCatalog: readonly EnterpriseProviderCatalogEntry[] = [
  { id: 'oidc-generic', protocol: 'OIDC', label: 'Generic OIDC', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION, recommended: true },
  { id: 'entra', protocol: 'OIDC', label: 'Microsoft Entra ID', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'okta', protocol: 'OIDC', label: 'Okta', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'keycloak', protocol: 'OIDC', label: 'Keycloak', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'casdoor', protocol: 'OIDC', label: 'Casdoor', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'authing', protocol: 'OIDC', label: 'Authing', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'aliyun-idaas', protocol: 'OIDC', label: 'Alibaba Cloud IDaaS', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'huawei-oneaccess', protocol: 'OIDC', label: 'Huawei Cloud OneAccess', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'saml-generic', protocol: 'SAML', label: 'SAML 2.0', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'cas-generic', protocol: 'CAS', label: 'CAS 2.0 / 3.0', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'ldap-generic', protocol: 'LDAP', label: 'LDAP', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'ad-generic', protocol: 'AD', label: 'Active Directory', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'feishu', protocol: 'FEISHU', label: 'Feishu', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'dingtalk', protocol: 'DINGTALK', label: 'DingTalk', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'wecom', protocol: 'WECOM', label: 'WeCom', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
  { id: 'gateway', protocol: 'GATEWAY', label: 'Trusted gateway', lastReviewed: OIDC_PROVIDER_CATALOG_VERSION },
]

export function findOidcProviderPreset(id: string) {
  return oidcProviderPresets.find((preset) => preset.id === id) ?? oidcProviderPresets[0]
}
