import { useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { DomainChallenge } from '@/api/organization-domains'
import { copyToClipboard } from '@/shared/lib/clipboard'
import { Button } from '@/shared/ui/button'

type CopyField = 'recordName' | 'recordValue' | 'dnsConfiguration'
const copyControl = 'h-auto min-h-11 max-w-full whitespace-normal lg:min-h-9'

export function DomainProof({ proof }: { proof: DomainChallenge & { recordName: string; recordValue: string } }) {
  const { t } = useTranslation()
  const [feedback, setFeedback] = useState<{ field: CopyField; result: 'copied' | 'copyFailed' }>()
  const latestCopy = useRef(0)
  const copy = async (field: CopyField, value: string) => {
    const attempt = ++latestCopy.current
    setFeedback(undefined)
    try {
      await copyToClipboard(value)
      if (attempt === latestCopy.current) setFeedback({ field, result: 'copied' })
    } catch {
      if (attempt === latestCopy.current) setFeedback({ field, result: 'copyFailed' })
    }
  }
  const copyConfiguration = () => {
    const absoluteName = proof.recordName.endsWith('.') ? proof.recordName : `${proof.recordName}.`
    const expiry = proof.claim.challengeExpiresAt ? ` ; ${t('organizationDomains.expires')} ${proof.claim.challengeExpiresAt}` : ''
    return copy('dnsConfiguration', `${absoluteName} IN TXT "${proof.recordValue}"${expiry}`)
  }
  return (
    <div className="grid min-w-0 grid-cols-1 gap-3 rounded-md bg-muted/40 p-3 text-sm">
      <h4 className="font-semibold">{t('organizationDomains.dnsInstructions')}</h4>
      <p id={`domain-handoff-${proof.claim.id}`}>{t('organizationDomains.oneTimeProof')}</p>
      <dl className="grid min-w-0 grid-cols-1 gap-3">
        <div><dt className="text-muted-foreground">{t('organizationDomains.recordType')}</dt><dd>TXT</dd></div>
        {([
          ['recordName', 'copyName', proof.recordName],
          ['recordValue', 'copyValue', proof.recordValue],
        ] as const).map(([label, action, value]) => (
          <div key={label} className="min-w-0">
            <dt className="text-muted-foreground">{t(`organizationDomains.${label}`)}</dt>
            <dd className="mt-1 grid min-w-0 grid-cols-1 justify-items-start gap-2">
              <code dir="ltr" className="block min-w-0 max-w-full select-all whitespace-normal [overflow-wrap:anywhere]">{value}</code>
              <Button variant="outline" size="sm" className={copyControl} onClick={() => void copy(label, value)}>{t(`organizationDomains.${action}`)}</Button>
            </dd>
          </div>
        ))}
      </dl>
      <div><Button size="sm" variant="outline" className={copyControl} onClick={() => void copyConfiguration()}>{t('organizationDomains.copyDns')}</Button></div>
      <p role="status" className="empty:sr-only">{feedback && t(`organizationDomains.${feedback.result}`, { field: t(`organizationDomains.${feedback.field}`) })}</p>
    </div>
  )
}
