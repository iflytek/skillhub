import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useEffect, useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { Trans, useTranslation } from 'react-i18next'
import { ArrowRight, Eye, EyeOff, LockKeyhole, UserRound } from 'lucide-react'
import { authApi, getEnterpriseCasRuntimeConfig, getEnterpriseLdapRuntimeConfig, getEnterpriseOidcRuntimeConfig, getEnterpriseSamlRuntimeConfig, getEnterpriseGatewayRuntimeConfig, getSessionBootstrapRuntimeConfig } from '@/api/client'
import { AuthShell } from '@/features/auth/auth-shell'
import { AuthMethodButtonList } from '@/features/auth/login-button'
import { SessionBootstrapEntry } from '@/features/auth/session-bootstrap-entry'
import { EnterpriseLoginEntry } from '@/features/auth/enterprise-login-entry'
import { clearEnterpriseLoginRecovery, getEnterpriseLoginRecovery, validateEnterpriseReturnTo, type LoginSearch } from '@/features/auth/enterprise-login-recovery'
import { useAuth } from '@/features/auth/use-auth'
import { useAuthMethods } from '@/features/auth/use-auth-methods'
import { useLocalAuthCapabilities } from '@/features/auth/use-local-auth-capabilities'
import { usePasswordLogin } from '@/features/auth/use-password-login'
import { clearSessionScopedQueries } from '@/features/notification/notification-session'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { resolveAuthReturnTo } from '@/shared/lib/auth-route'
import { withBasePath } from '@/shared/lib/base-path'
import { useCopyToClipboard } from '@/shared/lib/clipboard'

/**
 * Authentication entry page.
 *
 * It combines password login, OAuth entry points, and optional session-bootstrap support while
 * preserving the route the user originally intended to visit.
 */
export function LoginPage() {
  const search = useSearch({ from: '/login' })
  const scope = JSON.stringify([search.organization, search.returnTo, search.reason, search.enterpriseError, search.enterpriseRequestId, search.enterpriseResume])
  return <LoginEntry key={scope} search={search} />
}

function LoginEntry({ search }: { search: LoginSearch }) {
  const { t } = useTranslation()
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const loginMutation = usePasswordLogin()
  const bootstrapConfig = getSessionBootstrapRuntimeConfig()
  const enterpriseOidcConfig = getEnterpriseOidcRuntimeConfig()
  const enterpriseLdapEnabled = getEnterpriseLdapRuntimeConfig().enabled
  const enterpriseCasEnabled = getEnterpriseCasRuntimeConfig().enabled
  const enterpriseSamlEnabled = getEnterpriseSamlRuntimeConfig().enabled
  const enterpriseGatewayEnabled = getEnterpriseGatewayRuntimeConfig().enabled
  const enterpriseEnabled = enterpriseOidcConfig.enabled || enterpriseLdapEnabled || enterpriseCasEnabled || enterpriseSamlEnabled || enterpriseGatewayEnabled
  const enterpriseUnavailable = search.enterpriseError === 'unavailable'
  const enterpriseCancelled = search.enterpriseResume === 'cancelled'
  const recovering = enterpriseUnavailable || enterpriseCancelled
  const [recovery] = useState(() => recovering ? getEnterpriseLoginRecovery() : undefined)
  const organization = recovering ? recovery?.organization : search.organization
  const organizationEntry = Boolean(organization) || recovering || search.reason === 'enterpriseDiscovery'
  const [resolvedOrganization, setResolvedOrganization] = useState<{ displayName?: string; slug: string; loginPolicyState?: string } | undefined>(
    () => organization ? { slug: organization } : undefined,
  )
  const organizationFirst = organizationEntry || search.reason === 'skillAccess'
  const returnTo = recovering ? recovery?.returnTo ?? '/'
    : organizationFirst ? validateEnterpriseReturnTo(search.returnTo) ?? '/' : resolveAuthReturnTo(search.returnTo)
  const enterpriseReturnTo = validateEnterpriseReturnTo(returnTo) ?? '/'
  const { user, isLoading: sessionLoading, error: sessionError } = useAuth(organizationEntry)
  const [reauthenticateOidc, setReauthenticateOidc] = useState(false)
  const [copiedRequestId, copyRequestId] = useCopyToClipboard()
  const signOut = useMutation({
    mutationFn: authApi.logout,
    retry: false,
    meta: { skipGlobalErrorHandler: true },
    onSuccess: async () => {
      clearEnterpriseLoginRecovery()
      await queryClient.cancelQueries({ queryKey: ['auth', 'me'] })
      clearSessionScopedQueries(queryClient)
      queryClient.setQueryData(['auth', 'me'], null)
      setReauthenticateOidc(true)
    },
  })
  const requiresSignOut = organizationEntry && Boolean(user)
  const showSignInMethods = !organizationEntry || (!sessionLoading && !sessionError && !requiresSignOut)

  useEffect(() => {
    if (recovering) return
    const previous = getEnterpriseLoginRecovery()
    if (previous && (previous.organization !== organization || previous.returnTo !== enterpriseReturnTo)) {
      clearEnterpriseLoginRecovery()
    }
  }, [organization, enterpriseReturnTo, recovering])
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [loginMode, setLoginMode] = useState<'personal' | 'organization'>(
    organizationFirst && (bootstrapConfig.enabled || enterpriseEnabled) ? 'organization' : 'personal',
  )
  const [fieldErrors, setFieldErrors] = useState<{ username?: string, password?: string }>({})
  const {
    data: authMethods, isLoading: authMethodsLoading, isError: authMethodsError,
    isFetching: authMethodsFetching, refetch: refetchAuthMethods,
  } = useAuthMethods(returnTo)
  const {
    data: localCapabilities, isLoading: localCapabilitiesLoading, isError: localCapabilitiesError,
    isFetching: localCapabilitiesFetching, refetch: refetchLocalCapabilities,
  } = useLocalAuthCapabilities()
  const passwordEnabled = localCapabilities?.passwordLoginEnabled
    ?? (localCapabilitiesError && !authMethodsError && authMethods?.some((method) => method.methodType === 'PASSWORD') === true)
  const organizationRequiresEnterprise = organizationEntry && resolvedOrganization?.loginPolicyState === 'REQUIRED'
  const effectiveLoginMode = organizationRequiresEnterprise ? 'organization' : passwordEnabled ? loginMode : 'organization'
  const disabledMessage = search.reason === 'accountDisabled' ? t('error.auth.local.accountDisabled') : null
  const bootstrapMethod = authMethods?.find((method) => method.methodType === 'SESSION_BOOTSTRAP')
  const hasOrganizationMethod = bootstrapConfig.enabled || enterpriseEnabled
  const hasExternalMethods = authMethods?.some((method) => method.methodType === 'OAUTH_REDIRECT')
  const noLoginMethod = !passwordEnabled && !hasOrganizationMethod && !hasExternalMethods
  const configUnavailable = noLoginMethod && (localCapabilitiesError || authMethodsError)
    && !localCapabilitiesLoading && !authMethodsLoading

  function chooseLoginMode(mode: 'personal' | 'organization') {
    if (mode === 'personal') clearEnterpriseLoginRecovery()
    setLoginMode(mode)
  }

  function retryLoginConfig() {
    if (localCapabilitiesError) void refetchLocalCapabilities()
    if (authMethodsError) void refetchAuthMethods()
  }

  async function handleSubmit(event: React.FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const trimmedUsername = username.trim()
    const nextFieldErrors: { username?: string, password?: string } = {}

    if (!trimmedUsername) {
      nextFieldErrors.username = t('login.usernameRequired')
    }
    if (!password) {
      nextFieldErrors.password = t('login.passwordRequired')
    }
    if (nextFieldErrors.username || nextFieldErrors.password) {
      setFieldErrors(nextFieldErrors)
      return
    }

    setFieldErrors({})
    try {
      await loginMutation.mutateAsync({ username: trimmedUsername, password })
      clearEnterpriseLoginRecovery()
      await navigate({ to: returnTo })
    } catch {
      // mutation state drives the error UI
    }
  }

  const organizationDisplayName = resolvedOrganization?.displayName || resolvedOrganization?.slug
  return (
    <AuthShell organizationMode={organizationEntry} organization={resolvedOrganization}>
      <div className="flex flex-col gap-5 animate-fade-up xl:min-h-[calc(100svh-12rem)]">
        <div className="space-y-2">
          {!organizationEntry ? <p className="text-sm font-medium text-muted-foreground">{t('login.eyebrow')}</p> : null}
          <h1 className="text-3xl font-bold tracking-tight text-foreground sm:text-4xl">
            {organizationEntry && organizationDisplayName
              ? t('login.organizationSignInTitle', { organization: organizationDisplayName })
              : t(organizationEntry ? 'login.tabEnterprise' : 'login.title')}
          </h1>
          {!organizationEntry ? <p className="text-sm text-muted-foreground">{t('login.subtitle')}</p> : null}
        </div>

        {disabledMessage ? (
          <div className="rounded-xl border border-red-200 bg-red-50 px-4 py-3 text-sm text-red-700">
            {disabledMessage}
          </div>
        ) : null}
        {enterpriseUnavailable ? (
          <div className="space-y-1 rounded-lg border border-border bg-muted/40 p-3 text-sm text-foreground">
            <p role="alert">{t('login.enterpriseSignInUnavailable')}</p>
            {search.enterpriseRequestId ? (
              <div className="flex flex-wrap items-center gap-2">
                <p role="status" className="text-xs text-muted-foreground">
                  {t('login.enterpriseSignInRequestId', { requestId: search.enterpriseRequestId })}
                </p>
                <Button type="button" size="sm" variant="outline" onClick={() => copyRequestId(search.enterpriseRequestId ?? '')}>
                  {copiedRequestId ? t('organizationSetupLinks.copied') : t('organizationSetupLinks.copy')}
                </Button>
              </div>
            ) : null}
          </div>
        ) : null}
        {reauthenticateOidc ? (
          <p role="status" className="rounded-lg border border-border bg-muted/40 p-3 text-sm text-foreground">
            {t('login.organizationSignOutIdpHint')}
          </p>
        ) : null}
        {enterpriseCancelled ? (
          <p role="status" className="rounded-lg border border-border bg-muted/40 p-3 text-sm text-foreground">
            {t('login.enterpriseSignInCancelled')}
          </p>
        ) : null}
        {organizationEntry && !enterpriseEnabled && !enterpriseUnavailable ? (
          <p role="status" className="text-sm text-muted-foreground">{t('login.organizationLinkUnavailable')}</p>
        ) : null}
        {organizationEntry && sessionLoading ? <p role="status" className="text-sm text-muted-foreground">{t('common.loading')}</p> : null}
        {organizationEntry && sessionError ? (
          <div className="space-y-2">
            <p role="alert" className="text-sm text-destructive">{t('login.organizationSessionUnavailable')}</p>
            <Button type="button" variant="outline" onClick={() => void queryClient.invalidateQueries({ queryKey: ['auth', 'me'] })}>
              {t('login.retryConfig')}
            </Button>
          </div>
        ) : null}
        {requiresSignOut && user ? (
          <section className="space-y-3 rounded-lg border border-border p-4">
            <h2 className="text-base font-semibold [overflow-wrap:anywhere]" dir="auto">
              {t('login.organizationCurrentSession', { account: user.displayName || user.userId })}
            </h2>
            <p className="text-sm text-muted-foreground">{t('login.organizationSessionChoice')}</p>
            <div className="flex flex-col gap-2 sm:flex-row sm:flex-wrap" aria-busy={signOut.isPending}>
              <Button type="button" size="lg" className="h-auto min-h-11 whitespace-normal text-center" disabled={signOut.isPending}
                onClick={() => {
                  clearEnterpriseLoginRecovery()
                  window.location.assign(withBasePath(returnTo))
                }}>
                {t('login.organizationContinueSession')}
              </Button>
              <Button type="button" size="lg" variant="outline" className="h-auto min-h-11 whitespace-normal text-center" disabled={signOut.isPending}
                onClick={() => signOut.mutate()}>
                {t(signOut.isPending ? 'login.organizationSigningOut' : 'login.organizationSignOutAndSwitch')}
              </Button>
            </div>
            {signOut.isError ? <p role="alert" className="text-sm text-destructive">{t('login.organizationSignOutFailed')}</p> : null}
          </section>
        ) : null}

        {organizationRequiresEnterprise ? (
          <p role="status" className="rounded-lg border border-amber-500/30 bg-amber-500/10 p-3 text-sm text-amber-900 dark:text-amber-200">
            {t('login.organizationEnterpriseRequired')}
          </p>
        ) : null}
        {showSignInMethods && hasOrganizationMethod && passwordEnabled && !organizationRequiresEnterprise ? (
          <div role="group" aria-label={t('login.loginMode')} className="grid grid-cols-2 rounded-lg border border-slate-200 bg-slate-50 p-1 dark:border-slate-700 dark:bg-slate-900">
            <button data-analytics-id="auth.personal.select" type="button" aria-pressed={loginMode === 'personal'} onClick={() => chooseLoginMode('personal')} className={`h-11 rounded-md text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-sky-500 xl:h-10 ${loginMode === 'personal' ? 'bg-sky-100 text-sky-900 dark:bg-sky-900 dark:text-sky-100' : 'text-muted-foreground hover:text-foreground'}`}>
              {t('login.tabPersonal')}
            </button>
            <button data-analytics-id="auth.enterprise.select" type="button" aria-pressed={loginMode === 'organization'} onClick={() => chooseLoginMode('organization')} className={`h-11 rounded-md text-sm font-medium transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-sky-500 xl:h-10 ${loginMode === 'organization' ? 'bg-sky-100 text-sky-900 dark:bg-sky-900 dark:text-sky-100' : 'text-muted-foreground hover:text-foreground'}`}>
              {t('login.tabEnterprise')}
            </button>
          </div>
        ) : null}

        {showSignInMethods && passwordEnabled ? <div hidden={effectiveLoginMode !== 'personal'}>
        <form data-analytics-id="auth.login.submit" className="space-y-4" onSubmit={handleSubmit}>
              <div className="space-y-2">
                <label className="text-sm font-medium" htmlFor="username">{t('login.username')}</label>
                <div className="relative">
                  <UserRound aria-hidden="true" className="absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-muted-foreground" />
                  <Input
                    id="username"
                    autoComplete="username"
                    value={username}
                    onChange={(event) => {
                      setUsername(event.target.value)
                      if (fieldErrors.username) {
                        setFieldErrors((current) => ({ ...current, username: undefined }))
                      }
                    }}
                    placeholder={t('login.usernamePlaceholder')}
                    aria-invalid={fieldErrors.username ? 'true' : 'false'}
                    className="h-11 pl-10 xl:h-10"
                  />
                </div>
                {fieldErrors.username ? (
                  <p className="text-sm text-red-600">{fieldErrors.username}</p>
                ) : null}
              </div>
              <div className="space-y-2">
                <div className="flex items-center justify-between gap-3">
                  <label className="text-sm font-medium" htmlFor="password">{t('login.password')}</label>
                  <Link data-analytics-id="auth.password.reset.open" to="/reset-password" className="text-sm font-medium text-sky-700 hover:underline dark:text-sky-300">
                    {t('login.forgotPassword')}
                  </Link>
                </div>
                <div className="relative">
                  <LockKeyhole aria-hidden="true" className="absolute left-3 top-1/2 h-5 w-5 -translate-y-1/2 text-muted-foreground" />
                  <Input
                    id="password"
                    type={showPassword ? 'text' : 'password'}
                    autoComplete="current-password"
                    value={password}
                    onChange={(event) => {
                      setPassword(event.target.value)
                      if (fieldErrors.password) {
                        setFieldErrors((current) => ({ ...current, password: undefined }))
                      }
                    }}
                    placeholder={t('login.passwordPlaceholder')}
                    className="h-11 pl-10 pr-12 xl:h-10"
                    aria-invalid={fieldErrors.password ? 'true' : 'false'}
                  />
                  <button data-analytics-id="auth.password.visibility"
                    type="button"
                    aria-label={showPassword ? t('login.hidePassword') : t('login.showPassword')}
                    aria-pressed={showPassword}
                    onClick={() => setShowPassword((current) => !current)}
                    className="absolute inset-y-0 right-0 flex w-12 items-center justify-center text-muted-foreground transition-colors hover:text-foreground"
                  >
                    {showPassword ? <EyeOff className="h-4 w-4" /> : <Eye className="h-4 w-4" />}
                  </button>
                </div>
                {fieldErrors.password ? (
                  <p className="text-sm text-red-600">{fieldErrors.password}</p>
                ) : null}
              </div>
              {loginMutation.error ? (
                <p className="text-sm text-red-600">{loginMutation.error.message}</p>
              ) : null}
              <Button className="h-11 w-full bg-[#315b86] text-white hover:bg-[#25496d] dark:bg-sky-300 dark:text-sky-950 dark:hover:bg-sky-200 xl:h-10" disabled={loginMutation.isPending} type="submit">
                {loginMutation.isPending ? t('login.submitting') : t('login.submit')}
                <ArrowRight aria-hidden="true" className="ml-2 h-4 w-4" />
              </Button>
        </form>
        </div> : null}

        {showSignInMethods && configUnavailable ? (
          <div className="flex flex-wrap items-center gap-3 rounded-lg border border-border bg-muted/40 p-3">
            <p role="alert" className="text-sm text-foreground">{t('login.configUnavailable')}</p>
            <Button type="button" variant="outline" size="sm" disabled={authMethodsFetching || localCapabilitiesFetching}
              onClick={retryLoginConfig}>
              {t('login.retryConfig')}
            </Button>
          </div>
        ) : null}
        {showSignInMethods && localCapabilities && noLoginMethod && !configUnavailable && !authMethodsLoading ? (
          <p className="text-sm text-muted-foreground">{t('systemConfig.passwordDisabled')}</p>
        ) : null}

        {showSignInMethods && bootstrapConfig.enabled && !organizationRequiresEnterprise ? (
          <div hidden={effectiveLoginMode !== 'organization'} className="space-y-2">
            <SessionBootstrapEntry
              methodDisplayName={bootstrapMethod?.displayName}
              onAuthenticated={() => {
                clearEnterpriseLoginRecovery()
                return navigate({ to: returnTo })
              }}
              compact
            />
            <p className="text-sm text-muted-foreground">{t('login.orgLoginHint')}</p>
          </div>
        ) : null}

        {enterpriseEnabled && (!organizationEntry || (!sessionLoading && !sessionError)) ? (
          <div hidden={effectiveLoginMode !== 'organization' && !requiresSignOut}>
            <EnterpriseLoginEntry returnTo={enterpriseReturnTo} oidcEnabled={enterpriseOidcConfig.enabled} ldapEnabled={enterpriseLdapEnabled}
              casEnabled={enterpriseCasEnabled} samlEnabled={enterpriseSamlEnabled} gatewayEnabled={enterpriseGatewayEnabled} organization={organization} requiresSignOut={requiresSignOut || signOut.isPending}
              reauthenticateOidc={reauthenticateOidc} active={effectiveLoginMode === 'organization' || requiresSignOut}
              onOrganizationResolved={organizationEntry ? setResolvedOrganization : undefined} />
          </div>
        ) : null}

        {showSignInMethods && (authMethodsLoading || hasExternalMethods) && !organizationRequiresEnterprise ? (
          <section className="space-y-3" aria-label={t('login.otherMethods')}>
            <div className="flex items-center gap-3 text-xs text-muted-foreground before:h-px before:flex-1 before:bg-border after:h-px after:flex-1 after:bg-border">
              {t('login.otherMethods')}
            </div>
            <AuthMethodButtonList methods={authMethods} isLoading={authMethodsLoading} compact />
          </section>
        ) : null}

        {showSignInMethods && localCapabilities?.registrationAvailable && !organizationRequiresEnterprise ? (
          organizationEntry ? <p className="text-center text-sm text-muted-foreground">{t('login.organizationJoinHelp')}</p> : (
            <p className="text-center text-sm text-muted-foreground">
              {t('login.noAccount')}
              {' '}
              <Link data-analytics-id="auth.register.open" to="/register" search={{ returnTo }} className="font-medium text-sky-700 hover:underline dark:text-sky-300">
                {t('login.register')}
              </Link>
            </p>
          )
        ) : null}

        <p className="mt-auto text-center text-xs text-muted-foreground">
          <Trans
            t={t}
            i18nKey="login.agreement"
            components={{
              terms: <Link data-analytics-id="navigation.terms.open" to="/terms" className="text-primary hover:underline" />,
              privacy: <Link data-analytics-id="navigation.privacy.open" to="/privacy" className="text-primary hover:underline" />,
            }}
          />
        </p>
      </div>
    </AuthShell>
  )
}
