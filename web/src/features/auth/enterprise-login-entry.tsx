import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useTranslation } from 'react-i18next'
import { ArrowRight, Search } from 'lucide-react'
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

  function discover(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const value = identifier.trim()
    if (!value) return

    if (value.toLowerCase() !== submittedIdentifier?.toLowerCase()) clearEnterpriseLoginRecovery()
    setSelectedAction(undefined)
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
      <div className="space-y-1">
        {!organization ? <h2 className="text-base font-semibold text-foreground">{t(ldapEnabled || casEnabled ? 'login.tabEnterprise' : 'login.enterpriseTitle')}</h2> : null}
        <p className="text-sm text-muted-foreground">{t('login.enterpriseHint')}</p>
      </div>
      <form className="space-y-3" onSubmit={discover} aria-busy={discovery.isFetching}>
        <label className="space-y-2 text-sm font-medium" htmlFor="enterprise-identifier">
          <span>{t('login.enterpriseIdentifier')}</span>
          <Input
            ref={identifierInput}
            id="enterprise-identifier"
            value={identifier}
            onChange={(event) => setIdentifier(event.target.value)}
            placeholder={t('login.enterpriseIdentifierPlaceholder')}
            autoComplete="organization"
            maxLength={64}
          />
        </label>
        <Button className="h-11 w-full xl:h-10" disabled={!identifier.trim()} type="submit">
          <Search aria-hidden="true" className="h-4 w-4" />
          {t('login.enterpriseFind')}
        </Button>
      </form>

      {discovery.isFetching ? <p role="status" className="text-sm text-muted-foreground">{t('login.enterpriseSearching')}</p> : null}
      {discovery.isError ? <p role="alert" className="text-sm text-destructive">{t('login.enterpriseDiscoveryUnavailable')}</p> : null}
      {options?.length === 0 ? (
        <p role="status" className="rounded-lg border border-border bg-muted/40 px-3 py-2 text-sm text-muted-foreground">
          {t(organization ? 'login.organizationLinkUnavailable' : 'login.noEnterpriseMethods')}
        </p>
      ) : null}
      {options?.map((organization) => (
        <section key={organization.slug} className="space-y-2 rounded-xl border border-border bg-muted/20 p-3" aria-label={organization.displayName}>
          <div>
            <p className="break-words text-sm font-medium text-foreground">{organization.displayName}</p>
            <p className="break-words text-xs text-muted-foreground">{organization.slug}</p>
          </div>
          <div className="grid grid-cols-1 gap-2">
            {organization.loginOptions.map((option) => {
              const isLdap = !!option.handle
              const expanded = active && !requiresSignOut && isLdap && selectedAction === option.actionUrl
              return (
                <div className="flex flex-col gap-3" key={option.actionUrl}>
                  <Button
                    type="button"
                    variant="outline"
                    className="h-auto min-h-11 w-full flex-col items-start gap-0.5 whitespace-normal py-2 text-left sm:flex-row sm:items-center sm:justify-between sm:gap-2 xl:min-h-9"
                    aria-expanded={isLdap ? expanded : undefined}
                    disabled={requiresSignOut}
                    onClick={() => {
                      if (isLdap) setSelectedAction(expanded ? undefined : option.actionUrl)
                      else startRedirect(organization.slug, option.actionUrl, option.protocol !== 'CAS')
                    }}
                  >
                    <span className="min-w-0 max-w-full break-words sm:flex-1">{option.displayName}</span>
                    {isLdap || option.protocol === 'CAS' ? (
                      <span className="max-w-full break-words text-xs text-muted-foreground sm:shrink-0" aria-hidden={isLdap}>
                        {t(isLdap ? 'login.ldapProtocol' : 'organizationCas.protocol')}
                      </span>
                    ) : <ArrowRight aria-hidden="true" className="h-4 w-4 shrink-0" />}
                  </Button>
                  {expanded && option.handle ? <LdapSignIn organization={organization.slug} publicHandle={option.handle} returnTo={returnTo} /> : null}
                </div>
              )
            })}
          </div>
        </section>
      ))}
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
