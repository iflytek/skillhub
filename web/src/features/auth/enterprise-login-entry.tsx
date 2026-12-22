import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { skipToken, useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ArrowRight, Building2, ChevronDown, KeyRound, Search, Users } from 'lucide-react'
import { ApiError, authApi } from '@/api/client'
import type { EnterpriseLoginOption } from '@/api/types'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { clearEnterpriseLoginRecovery, parseOrganizationSlug, rememberEnterpriseLogin, validateEnterpriseReturnTo } from './enterprise-login-recovery'
import { withBasePath } from '@/shared/lib/base-path'
import { normalizeEnterpriseDomain } from '@/shared/lib/enterprise-domain'

const OIDC_ACTION = /^\/api\/v1\/auth\/enterprise\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/
const LDAP_ACTION = /^\/api\/v1\/auth\/enterprise\/ldap\/([A-Za-z0-9_-]+)\/login$/
const CAS_ACTION = /^\/api\/v1\/auth\/enterprise\/cas\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/
const SAML_ACTION = /^\/api\/v1\/auth\/enterprise\/saml\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/
const GATEWAY_ACTION = /^\/api\/v1\/auth\/enterprise\/gateway\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/

function domainFromWorkEmail(input: string): string | undefined {
  const parts = input.trim().split('@')
  if (parts.length !== 2) return undefined
  const [local, domain] = parts
  if (!/^[\p{L}\p{N}\p{M}.!#$%&'*+/=?^_`{|}~-]+$/u.test(local)
    || local.startsWith('.') || local.endsWith('.') || local.includes('..') || domain !== domain.trim()) return undefined
  const localBytes = new TextEncoder().encode(local).length
  const normalized = normalizeEnterpriseDomain(domain)
  return normalized && localBytes <= 64 && localBytes + 1 + normalized.length <= 254 ? normalized : undefined
}

interface EnterpriseLoginEntryProps {
  returnTo?: string
  oidcEnabled?: boolean
  ldapEnabled?: boolean
  casEnabled?: boolean
  samlEnabled?: boolean
  gatewayEnabled?: boolean
  active?: boolean
  organization?: string
  requiresSignOut?: boolean
  reauthenticateOidc?: boolean
  onOrganizationResolved?: (organization: { displayName?: string; slug: string; loginPolicyState?: string }) => void
}

export function EnterpriseLoginEntry(props: EnterpriseLoginEntryProps) {
  return props.active === false ? null : <EnterpriseLookup key={props.organization} {...props} />
}

function EnterpriseLookup({
  returnTo: destination, oidcEnabled = true, ldapEnabled = true, casEnabled = false, samlEnabled = false, gatewayEnabled = false, organization,
  requiresSignOut = false, reauthenticateOidc = false, onOrganizationResolved,
}: EnterpriseLoginEntryProps) {
  const { t } = useTranslation()
  const returnTo = validateEnterpriseReturnTo(destination)
  const [mode, setMode] = useState<'emailDomain' | 'identifier'>(organization ? 'identifier' : 'emailDomain')
  const emailMode = mode === 'emailDomain'
  const [invalid, setInvalid] = useState(false)
  const [identifier, setIdentifier] = useState(organization ?? '')
  const [submittedIdentifier, setSubmittedIdentifier] = useState(organization)
  const identifierInput = useRef<HTMLInputElement>(null)
  const lookup = useRef<HTMLFormElement>(null)
  const resultsHeading = useRef<HTMLHeadingElement>(null)
  const focusResults = useRef(false)
  const resultsId = useId()
  const [selectedAction, setSelectedAction] = useState<string>()
  const discovery = useQuery({
    queryKey: ['auth', 'enterpriseDiscovery', mode, submittedIdentifier, returnTo],
    queryFn: submittedIdentifier ? ({ signal }) => authApi.discoverEnterprise(
      emailMode ? { emailDomain: submittedIdentifier, returnTo } : { identifier: submittedIdentifier, returnTo }, signal,
    ) : skipToken,
    gcTime: 0,
    staleTime: 0,
    retry: false,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const searching = discovery.isFetching
  const linkedOrganization = !!organization && !emailMode && submittedIdentifier === organization
  const options = submittedIdentifier && !searching && !discovery.isError ? discovery.data?.organizations.flatMap((organization) => {
    if (!parseOrganizationSlug(organization.slug) || (!emailMode && organization.slug !== submittedIdentifier)) return []
    const loginOptions = organization.loginOptions.flatMap<EnterpriseLoginOption & { handle?: string }>((option) => {
      if (option.protocol === 'LDAP') {
        const handle = ldapEnabled ? LDAP_ACTION.exec(option.actionUrl)?.[1] : undefined
        return handle ? [{ ...option, handle }] : []
      }
      if (option.protocol === 'FEISHU' || option.protocol === 'DINGTALK' || option.protocol === 'WECOM') {
        return oidcEnabled && OIDC_ACTION.test(option.actionUrl) ? [option] : []
      }
      if (option.protocol === 'CAS') return casEnabled && CAS_ACTION.test(option.actionUrl) ? [option] : []
      if (option.protocol === 'SAML') return samlEnabled && SAML_ACTION.test(option.actionUrl) ? [option] : []
      if (option.protocol === 'GATEWAY') return gatewayEnabled && GATEWAY_ACTION.test(option.actionUrl) ? [option] : []
      return oidcEnabled && (option.protocol === 'OIDC' || option.protocol === undefined)
        && OIDC_ACTION.test(option.actionUrl) ? [option] : []
    })
    return loginOptions.length > 0 ? [{ ...organization, loginOptions }] : []
  }) : undefined

  useEffect(() => {
    if (reauthenticateOidc) identifierInput.current?.focus()
  }, [reauthenticateOidc])

  useEffect(() => {
    if (!linkedOrganization || !onOrganizationResolved || !submittedIdentifier) return
    const resolved = discovery.data?.organizations.find((item) => item.slug === submittedIdentifier)
    if (resolved) onOrganizationResolved({
      displayName: resolved.displayName,
      slug: resolved.slug,
      loginPolicyState: resolved.loginPolicyState,
    })
  }, [discovery.data, linkedOrganization, onOrganizationResolved, submittedIdentifier])

  useEffect(() => {
    if (!focusResults.current || discovery.isFetching) return
    focusResults.current = false
    if (lookup.current?.contains(document.activeElement)) resultsHeading.current?.focus()
  }, [discovery.isFetching])

  function discover(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (searching) return
    const value = emailMode ? domainFromWorkEmail(identifier) : parseOrganizationSlug(identifier.trim().toLowerCase())
    if (!value) {
      setInvalid(true)
      identifierInput.current?.focus()
      return
    }
    if (value !== submittedIdentifier) clearEnterpriseLoginRecovery()
    setSelectedAction(undefined)
    focusResults.current = true
    if (value === submittedIdentifier) void discovery.refetch()
    else setSubmittedIdentifier(value)
  }

  function changeInput(value: string) {
    setIdentifier(value)
    setSubmittedIdentifier(undefined)
    setSelectedAction(undefined)
    setInvalid(false)
    focusResults.current = false
    clearEnterpriseLoginRecovery()
  }

  function switchMode() {
    changeInput('')
    setMode(emailMode ? 'identifier' : 'emailDomain')
    identifierInput.current?.focus()
  }

  const error = discovery.error
  const rateLimited = error instanceof ApiError && error.status === 429
  const retrySeconds = rateLimited && 'retryAfterSeconds' in error && typeof error.retryAfterSeconds === 'number'
    ? error.retryAfterSeconds : undefined

  function startRedirect(organizationSlug: string, actionUrl: string, isOidc: boolean) {
    if (isOidc && reauthenticateOidc) {
      const url = new URL(actionUrl, 'https://skillhub.invalid')
      url.searchParams.set('reauthenticate', 'true')
      actionUrl = `${url.pathname}${url.search}`
    }
    rememberEnterpriseLogin(organizationSlug, returnTo)
    window.location.href = withBasePath(actionUrl)
  }

  return (
    <div className="space-y-4">
      {options?.map((organization) => (
        <section key={organization.slug} className="space-y-2" aria-labelledby={resultsId}>
          <div className="space-y-0.5">
            <h2 id={resultsId} ref={resultsHeading} tabIndex={-1}
              className="break-words text-base font-semibold text-foreground">{organization.displayName}</h2>
            <p className="break-words text-xs text-muted-foreground">{organization.slug}</p>
          </div>
          <div className="grid grid-cols-1 gap-2">
            {organization.loginOptions.map((option, index) => {
              const isLdap = !!option.handle
              const expanded = !requiresSignOut && isLdap && selectedAction === option.actionUrl
              const protocolId = `${resultsId}-protocol-${index}`
              return (
                <div className="flex flex-col gap-3" key={option.actionUrl}>
                  <Button
                    type="button"
                    variant="outline"
                    className="h-auto min-h-14 w-full gap-3 whitespace-normal rounded-xl px-3.5 py-3 text-left"
                    aria-label={option.displayName}
                    aria-describedby={protocolId}
                    aria-expanded={isLdap ? expanded : undefined}
                    disabled={requiresSignOut}
                    onClick={() => {
                      if (isLdap) setSelectedAction(expanded ? undefined : option.actionUrl)
                      else startRedirect(organization.slug, option.actionUrl, option.protocol === 'OIDC' || option.protocol === undefined)
                    }}
                  >
                    <span className="grid size-10 shrink-0 place-items-center rounded-lg bg-primary text-primary-foreground" aria-hidden="true">
                      {isLdap ? <Users className="size-4" />
                        : option.protocol === 'FEISHU' || option.protocol === 'DINGTALK' || option.protocol === 'WECOM' ? <Users className="size-4" />
                          : option.protocol === 'CAS' || option.protocol === 'SAML' ? <KeyRound className="size-4" />
                            : <Building2 className="size-4" />}
                    </span>
                    <span className="min-w-0 flex-1 break-words">
                      <span className="block font-medium">{option.displayName}</span>
                      <span id={protocolId} className="block text-xs text-muted-foreground">
                        {t(isLdap ? 'login.ldapProtocol' : option.protocol === 'CAS' ? 'organizationCas.protocol'
                          : option.protocol === 'FEISHU' ? 'organizationFeishu.protocol'
                            : option.protocol === 'DINGTALK' ? 'organizationDingtalk.protocol'
                              : `organizationOnboardingOverview.protocol.${option.protocol ?? 'OIDC'}`)}
                      </span>
                    </span>
                    {isLdap ? <ChevronDown aria-hidden="true" className={expanded ? 'size-4 shrink-0 rotate-180' : 'size-4 shrink-0'} />
                      : <ArrowRight aria-hidden="true" className="size-4 shrink-0" />}
                  </Button>
                  {expanded && option.handle ? <LdapSignIn organization={organization.slug} publicHandle={option.handle} returnTo={returnTo} /> : null}
                </div>
              )
            })}
          </div>
        </section>
      ))}
      <form ref={lookup} noValidate className="space-y-2 border-t border-border pt-3" onSubmit={discover} aria-busy={searching}>
        <Label htmlFor="enterprise-identifier">{t(emailMode ? 'login.enterpriseEmail' : 'login.enterpriseIdentifier')}</Label>
        <div className="flex flex-wrap gap-2">
          <Input ref={identifierInput} id="enterprise-identifier" value={identifier}
            type={emailMode ? 'email' : 'text'} inputMode={emailMode ? 'email' : 'text'} autoComplete="off"
            spellCheck={false} autoCapitalize="none" maxLength={emailMode ? 320 : 64}
            aria-invalid={invalid || undefined} aria-describedby={invalid ? `${resultsId}-error` : undefined}
            onChange={(event) => changeInput(event.target.value)}
            placeholder={emailMode ? 'name@example.com' : t('login.enterpriseIdentifierPlaceholder')} className="h-11 min-w-32 flex-1" />
          <Button variant={options?.length ? 'outline' : 'default'} className="h-auto min-h-11 max-w-full whitespace-normal"
            disabled={!identifier.trim()} aria-disabled={searching || undefined} type="submit">
            <Search aria-hidden="true" className="size-4 shrink-0" />
            {t(searching ? 'login.enterpriseSearching' : 'login.enterpriseFind')}
          </Button>
        </div>
        {invalid ? <p id={`${resultsId}-error`} role="alert" className="text-sm text-destructive">
          {t(emailMode ? 'login.enterpriseEmailInvalid' : 'login.enterpriseIdentifierInvalid')}
        </p> : null}
        <Button type="button" variant="link" className="h-auto min-h-11 max-w-full whitespace-normal px-0 underline underline-offset-4" onClick={switchMode}>
          {t(linkedOrganization ? 'login.enterpriseFindOther' : emailMode ? 'login.enterpriseUseShortName' : 'login.enterpriseUseEmail')}
        </Button>
      </form>
      <p role="status" className="sr-only">{searching ? t('login.enterpriseSearching') : ''}</p>
      {discovery.isError ? <p role="alert" className="text-sm text-destructive">
        {rateLimited ? t(retrySeconds ? 'login.enterpriseRateLimitedSeconds' : 'login.enterpriseRateLimited', { seconds: retrySeconds })
          : t('login.enterpriseDiscoveryUnavailable')}
      </p> : null}
      <div role="status" className="empty:hidden text-sm text-muted-foreground">
        {options?.length === 0 ? t(linkedOrganization ? 'login.organizationLinkUnavailable' : 'login.noEnterpriseMethods') : null}
      </div>
    </div>
  )
}

function LdapSignIn({ organization, publicHandle, returnTo }: { organization: string; publicHandle: string; returnTo?: string }) {
  const { t } = useTranslation()
  const id = useId()
  const usernameInput = useRef<HTMLInputElement>(null)
  const passwordInput = useRef<HTMLInputElement>(null)
  const inFlight = useRef<AbortController | null>(null)
  const [submitting, setSubmitting] = useState(false)
  const [error, setError] = useState(false)

  useEffect(() => {
    usernameInput.current?.focus()
    return () => inFlight.current?.abort()
  }, [])

  useEffect(() => {
    if (!error) return
    const password = passwordInput.current
    if (!password || (document.activeElement !== document.body && !password.form?.contains(document.activeElement))) return
    const username = usernameInput.current
    if (username?.value.trim()) password.focus()
    else username?.focus()
  }, [error])

  async function signIn(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const username = usernameInput.current?.value.trim()
    const input = passwordInput.current
    if (inFlight.current || !input) return
    if (!username || !input.value) {
      setError(true)
      return
    }
    const password = input.value
    input.value = ''
    const controller = new AbortController()
    inFlight.current = controller
    setSubmitting(true)
    setError(false)
    rememberEnterpriseLogin(organization, returnTo)
    try {
      const response = await authApi.loginEnterpriseLdap(publicHandle, { username, password, returnTo }, controller.signal)
      if (!controller.signal.aborted) {
        const destination = response.returnTo
        if (destination && /^\/login\/organization-confirmation\?attempt=d[A-Za-z0-9_-]{43}$/.test(destination)) {
          window.location.assign(withBasePath(destination))
          return
        }
        clearEnterpriseLoginRecovery()
        window.location.assign(withBasePath(validateEnterpriseReturnTo(destination) ?? '/'))
      }
    } catch {
      if (!controller.signal.aborted) {
        inFlight.current = null
        setSubmitting(false)
        setError(true)
      }
    }
  }

  return (
    <form className="flex flex-col gap-3" onSubmit={(event) => void signIn(event)} aria-busy={submitting}>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={`${id}-username`}>{t('login.ldapUsername')}</Label>
        <Input ref={usernameInput} id={`${id}-username`} autoComplete="username" maxLength={512} required disabled={submitting} />
      </div>
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={`${id}-password`}>{t('login.ldapPassword')}</Label>
        <Input ref={passwordInput} id={`${id}-password`} type="password" autoComplete="current-password" maxLength={4096}
          required disabled={submitting} aria-describedby={error ? `${id}-error` : undefined} />
      </div>
      {error ? <p id={`${id}-error`} role="alert" className="text-sm text-destructive">{t('login.ldapFailed')}</p> : null}
      <Button className="min-h-11 xl:min-h-9" type="submit" disabled={submitting}>{t(submitting ? 'login.ldapSigningIn' : 'login.ldapSignIn')}</Button>
    </form>
  )
}
