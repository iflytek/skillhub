import { useId, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import type { LdapConnectionConfiguration, OrganizationLoginConnection } from '@/api/client'
import { formatLocalDateTime } from '@/shared/lib/date-time'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'

type Revision = NonNullable<OrganizationLoginConnection['latestRevision']>
const labels = 'organizationLdapConnection'
const mappings = {
  OPENLDAP: { login: 'uid', subject: 'entryUUID' },
  ACTIVE_DIRECTORY: { login: 'sAMAccountName', subject: 'objectGUID' },
  AUTHENTIK: { login: 'cn', subject: 'uid' },
  CUSTOM: { login: '', subject: '' },
} satisfies Record<LdapConnectionConfiguration['directoryType'], { login: string; subject: string }>

export function ldapMapping(configuration: LdapConnectionConfiguration) {
  const mapping = mappings[configuration.directoryType]
  return {
    login: configuration.directoryType === 'AUTHENTIK' ? mapping.login : configuration.loginAttribute?.trim() || mapping?.login,
    subject: mapping?.subject,
  }
}

interface LdapChecks {
  basic: Revision['ldapConnectionCheck']
  employee: Revision['ldapEmployeeCheck']
  current: boolean
  required: boolean
  passed: boolean
  canActivate: boolean
  paused?: boolean
}

export function ldapChecks(revision: Revision, lastTestedRevisionId?: string): LdapChecks {
  const basic = revision.id && revision.ldapConnectionCheck?.revisionId === revision.id ? revision.ldapConnectionCheck : undefined
  const employee = basic?.success && revision.ldapEmployeeCheck?.revisionId === revision.id ? revision.ldapEmployeeCheck : undefined
  const current = !!revision.id && revision.id === lastTestedRevisionId && basic?.success === true && !!revision.secretConfigured
  const type = revision.ldapConfiguration?.directoryType
  const required = type === 'AUTHENTIK' || type === 'CUSTOM'
  const passed = basic?.success === true && employee?.success === true
  return { basic, employee, current, required, passed, canActivate: current && (type === 'OPENLDAP' || type === 'ACTIVE_DIRECTORY' || (required && passed)) }
}

const knownReasons = [
  'LDAP_TARGET', 'LDAP_TLS', 'LDAP_SERVICE_BIND', 'LDAP_BASE', 'LDAP_NOT_FOUND', 'LDAP_MULTIPLE',
  'LDAP_INVALID_USER', 'LDAP_INVALID_SUBJECT', 'LDAP_UNAVAILABLE',
]

function failureKey(reason?: string) {
  return reason && knownReasons.includes(reason) ? `${labels}.failure.${reason}` : `${labels}.probeError`
}

type CheckEmployee = (username: string) => Promise<boolean>

function EmployeeCheckForm({ onCheck, disabled, checking, attribute }: {
  onCheck: CheckEmployee
  disabled: boolean
  checking: boolean
  attribute: string
}) {
  const { t } = useTranslation()
  const id = useId()
  const [username, setUsername] = useState('')
  const [error, setError] = useState(false)
  return (
    <form className="flex min-w-0 flex-col gap-2" onSubmit={async (event) => {
      event.preventDefault()
      if (!username.trim() || disabled) return
      setError(false)
      try {
        if (await onCheck(username.trim())) setUsername('')
      } catch {
        setError(true)
      }
    }}>
      <Label htmlFor={id}>{t(`${labels}.sampleLogin`, { attribute })}</Label>
      <div className="flex flex-wrap items-center gap-2">
        <Input id={id} className="min-w-0 max-w-sm flex-[1_1_14rem]" autoComplete="off" spellCheck={false} autoCapitalize="none"
          value={username} onChange={(event) => { setUsername(event.target.value); setError(false) }} required maxLength={512}
          disabled={disabled} aria-describedby={error ? `${id}-hint ${id}-error` : `${id}-hint`} />
        <Button type="submit" variant="outline" aria-busy={checking} disabled={disabled || !username.trim()}>
          {t(checking ? 'dialog.processing' : `${labels}.checkEmployee`)}
        </Button>
      </div>
      <p id={`${id}-hint`} className="text-xs text-muted-foreground">{t(`${labels}.sampleHint`)}</p>
      {error ? <p id={`${id}-error`} role="alert" className="text-destructive">{t(`${labels}.requestFailed`)}</p> : null}
    </form>
  )
}

export function LdapRevisionChecks({ checks, testButton, testing, testError, active, lastLogin, disabled, checking, onCheck, attribute }: {
  checks: LdapChecks
  testButton: ReactNode
  testing: boolean
  testError: boolean
  active: boolean
  lastLogin?: string
  disabled: boolean
  checking: boolean
  onCheck?: CheckEmployee
  attribute: string
}) {
  const { t, i18n } = useTranslation()
  const { basic, employee, current, required } = checks
  const subjectFailure = employee?.failureReason === 'LDAP_INVALID_SUBJECT'
  const result = (success?: boolean) => t(`organizationOnboardingOverview.probeStatus.${success ? 'SUCCEEDED' : 'FAILED'}`)
  const skipped = t(`${labels}.notRun`)
  const guidance = checks.paused && required
    ? checks.passed ? undefined : current ? 'resumeEmployee' : 'resumeTest'
    : !current && basic?.success ? 'retest' : required ? 'required' : 'optional'
  const time = (value: string) => <time dateTime={value}>{formatLocalDateTime(value, i18n.language)}</time>
  return (
    <div className="flex w-full min-w-0 flex-col gap-3 break-words text-sm">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <span className="font-medium">{t(`${labels}.basicCheck`)}</span>
        <span role="status" className={basic?.success === false ? 'text-destructive' : undefined}>
          {testing ? t('dialog.processing') : basic ? result(basic.success) : skipped}
        </span>
        {testButton}
      </div>
      {testError ? <p role="alert" className="text-destructive">{t(`${labels}.requestFailed`)}</p> : null}
      {!testing && basic?.success === false ? <p role="alert" className="text-destructive">{t(failureKey(basic.failureReason))}</p> : null}
      <div className="flex flex-col gap-2" aria-live="polite">
        <dl className="grid gap-x-4 gap-y-1 sm:grid-cols-[minmax(0,15rem)_minmax(0,1fr)]">
          <dt className="text-muted-foreground">{t(`${labels}.lookup`)}</dt>
          <dd>{checking ? t('dialog.processing') : !testing && employee ? result(employee.success || subjectFailure) : skipped}</dd>
          <dt className="text-muted-foreground">{t(`${labels}.subjectCheck`)}</dt>
          <dd>{!testing && !checking && (employee?.success || subjectFailure) ? result(employee?.success) : skipped}</dd>
          <dt className="text-muted-foreground">{t('organizationOnboardingOverview.activeRevisionLogin')}</dt>
          <dd>{lastLogin ? time(lastLogin) : t(active ? 'organizationOnboardingOverview.awaitingTestLogin' : 'organizationOnboardingOverview.noRevisionLogin')}</dd>
        </dl>
        {!testing && !checking && employee?.success === false ? (
          <p className="text-destructive">{t(failureKey(employee.failureReason))} {!required && t(`${labels}.optionalWarning`)}</p>
        ) : null}
      </div>
      {testButton && !testing && guidance ? (
        <p className="text-xs text-muted-foreground">{t(`${labels}.${guidance}`)}</p>
      ) : null}
      {onCheck && current && !testing ? (
        <EmployeeCheckForm onCheck={onCheck} disabled={disabled} checking={checking} attribute={attribute} />
      ) : null}
    </div>
  )
}
