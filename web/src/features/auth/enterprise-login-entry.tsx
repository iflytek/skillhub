import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ArrowRight, ChevronDown, Search } from 'lucide-react'
import { authApi } from '@/api/client'
import type { EnterpriseLoginOption } from '@/api/types'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { clearEnterpriseLoginRecovery, parseOrganizationSlug, rememberEnterpriseLogin, validateEnterpriseReturnTo } from './enterprise-login-recovery'
import { withBasePath } from '@/shared/lib/base-path'

const OIDC_ACTION = /^\/api\/v1\/auth\/enterprise\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/
const LDAP_ACTION = /^\/api\/v1\/auth\/enterprise\/ldap\/([A-Za-z0-9_-]+)\/login$/
const CAS_ACTION = /^\/api\/v1\/auth\/enterprise\/cas\/[A-Za-z0-9_-]+\/start(?:\?[^#]*)?$/

interface EnterpriseLoginEntryProps {
  returnTo?: string
  oidcEnabled?: boolean
  ldapEnabled?: boolean
  casEnabled?: boolean
  active?: boolean
  organization?: string
  requiresSignOut?: boolean
  reauthenticateOidc?: boolean
}

export function EnterpriseLoginEntry({
  returnTo, oidcEnabled = true, ldapEnabled = true, casEnabled = false, active = true, organization,
  requiresSignOut = false, reauthenticateOidc = false,
}: EnterpriseLoginEntryProps) {
  const { t } = useTranslation()
  const [identifier, setIdentifier] = useState(organization ?? '')
  const [submittedIdentifier, setSubmittedIdentifier] = useState(organization)
  const identifierInput = useRef<HTMLInputElement>(null)
  const lookup = useRef<HTMLFormElement>(null)
  const resultsHeading = useRef<HTMLHeadingElement>(null)
  const focusResults = useRef(false)
  const resultsId = useId()
  const [selectedAction, setSelectedAction] = useState<string>()
  const discovery = useQuery({
    queryKey: ['auth', 'enterpriseDiscovery', submittedIdentifier, returnTo],
    queryFn: () => authApi.discoverEnterprise(submittedIdentifier ?? '', returnTo),
    enabled: active && Boolean(submittedIdentifier),
    gcTime: 0,
    staleTime: 0,
    retry: false,
    refetchOnWindowFocus: false,
    meta: { skipGlobalErrorHandler: true },
  })
  const searching = discovery.isFetching && identifier.trim().toLowerCase() === submittedIdentifier?.toLowerCase()
  const options = !discovery.isFetching && !discovery.isError ? discovery.data?.organizations.flatMap((organization) => {
    if (organization.slug !== submittedIdentifier?.toLowerCase() || !parseOrganizationSlug(organization.slug)) return []
    const loginOptions = organization.loginOptions.flatMap<EnterpriseLoginOption & { handle?: string }>((option) => {
      if (option.protocol === 'LDAP') {
        const handle = ldapEnabled ? LDAP_ACTION.exec(option.actionUrl)?.[1] : undefined
        return handle ? [{ ...option, handle }] : []
      }
      if (option.protocol === 'CAS') return casEnabled && CAS_ACTION.test(option.actionUrl) ? [option] : []
      return oidcEnabled && (option.protocol === 'OIDC' || option.protocol === undefined)
        && OIDC_ACTION.test(option.actionUrl) ? [option] : []
    })
    return loginOptions.length > 0 ? [{ ...organization, loginOptions }] : []
  }) : undefined

  useEffect(() => {
    if (reauthenticateOidc) identifierInput.current?.focus()
  }, [reauthenticateOidc])

  useEffect(() => {
    if (!focusResults.current || discovery.isFetching) return
    focusResults.current = false
    if (lookup.current?.contains(document.activeElement)) resultsHeading.current?.focus()
  }, [discovery.isFetching])

  function discover(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const value = identifier.trim()
    if (!value || searching) return

    if (value.toLowerCase() !== submittedIdentifier?.toLowerCase()) clearEnterpriseLoginRecovery()
    setSelectedAction(undefined)
    focusResults.current = true
    if (value === submittedIdentifier) void discovery.refetch()
    else setSubmittedIdentifier(value)
  }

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
              const expanded = active && !requiresSignOut && isLdap && selectedAction === option.actionUrl
              const protocolId = `${resultsId}-protocol-${index}`
              return (
                <div className="flex flex-col gap-3" key={option.actionUrl}>
                  <Button
                    type="button"
                    variant="outline"
                    className="h-auto min-h-11 w-full gap-3 whitespace-normal py-2 text-left"
                    aria-label={option.displayName}
                    aria-describedby={protocolId}
                    aria-expanded={isLdap ? expanded : undefined}
                    disabled={requiresSignOut}
                    onClick={() => {
                      if (isLdap) setSelectedAction(expanded ? undefined : option.actionUrl)
                      else startRedirect(organization.slug, option.actionUrl, option.protocol !== 'CAS')
                    }}
                  >
                    <span className="min-w-0 flex-1 break-words">
                      <span className="block">{option.displayName}</span>
                      <span id={protocolId} className="block text-xs text-muted-foreground">
                        {t(isLdap ? 'login.ldapProtocol' : option.protocol === 'CAS' ? 'organizationCas.protocol' : 'organizationOnboardingOverview.protocol.OIDC')}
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
      <form ref={lookup} className="space-y-2 border-t border-border pt-3" onSubmit={discover} aria-busy={searching}>
        <Label htmlFor="enterprise-identifier">{t('login.enterpriseIdentifier')}</Label>
        <div className="flex flex-wrap gap-2">
          <Input ref={identifierInput} id="enterprise-identifier" value={identifier}
            onChange={(event) => setIdentifier(event.target.value)} placeholder={t('login.enterpriseIdentifierPlaceholder')}
            autoComplete="organization" maxLength={64} className="h-11 min-w-32 flex-1" />
          <Button variant={options?.length ? 'outline' : 'default'} className="h-auto min-h-11 max-w-full whitespace-normal"
            disabled={!identifier.trim()} aria-disabled={searching || undefined} type="submit">
            <Search aria-hidden="true" className="size-4 shrink-0" />
            {t(searching ? 'login.enterpriseSearching' : 'login.enterpriseFind')}
          </Button>
        </div>
        {!options?.length ? <p className="text-sm text-muted-foreground">{t('login.enterpriseHint')}</p> : null}
      </form>
      {searching ? <p role="status" className="sr-only">{t('login.enterpriseSearching')}</p> : null}
      {discovery.isError ? <p role="alert" className="text-sm text-destructive">{t('login.enterpriseDiscoveryUnavailable')}</p> : null}
      {options?.length === 0 ? (
        <p role="status" className="text-sm text-muted-foreground">
          {t(organization ? 'login.organizationLinkUnavailable' : 'login.noEnterpriseMethods')}
        </p>
      ) : null}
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
        clearEnterpriseLoginRecovery()
        window.location.assign(withBasePath(validateEnterpriseReturnTo(response.returnTo) ?? '/'))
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
