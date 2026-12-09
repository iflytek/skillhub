import { useMutation } from '@tanstack/react-query'
import { useId, useState } from 'react'
import { useTranslation } from 'react-i18next'
import type { OrganizationLoginConnection } from '@/api/client'
import { samlAdminApi } from '@/api/organization-saml'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Textarea } from '@/shared/ui/textarea'

type Revision = NonNullable<OrganizationLoginConnection['latestRevision']>
type Configuration = NonNullable<Revision['samlConfiguration']>
type Certificate = NonNullable<Configuration['spCertificate']>
const ns = 'organizationSamlAdmin'

export function CertificateDetails({ certificate }: { certificate: Certificate }) {
  const { t, i18n } = useTranslation()
  const date = (value: string) => new Date(value).toLocaleDateString(i18n.language)
  return <div className="min-w-0 space-y-1">
    <code className="block break-all text-xs">{certificate.fingerprint}</code>
    {certificate.revoked ? <p className="text-sm text-destructive">{t(`${ns}.revoked`)}</p> : null}
    {certificate.notBefore && certificate.notAfter ? <p className="text-xs text-muted-foreground">{t(`${ns}.validity`, {
      from: date(certificate.notBefore), to: date(certificate.notAfter),
    })}</p> : null}
  </div>
}

export function SamlMetadataForm({ organizationId, connectionId, revisionId, configuration, refresh }: {
  organizationId: string; connectionId: string; revisionId: string; configuration?: Configuration; refresh: () => Promise<void>
}) {
  const { t } = useTranslation()
  const id = useId()
  const [xml, setXml] = useState('')
  const [fileError, setFileError] = useState(false)
  const [loadingFile, setLoadingFile] = useState(false)
  const [subjectKind, setSubjectKind] = useState(configuration?.subjectAttribute ? 'attribute' : 'nameId')
  const [attribute, setAttribute] = useState(configuration?.subjectAttribute || '')
  const [stable, setStable] = useState(false)
  const [approved, setApproved] = useState<string[]>([])
  const [reviewedRevision, setReviewedRevision] = useState<string>()
  const preview = useMutation({ mutationFn: () => samlAdminApi.preview(organizationId, connectionId, xml), gcTime: 0,
    retry: false, meta: { skipGlobalErrorHandler: true } })
  const save = useMutation({ mutationFn: () => samlAdminApi.revise(organizationId, connectionId, {
    expectedRevisionId: revisionId, metadataXml: xml, approvedFingerprints: approved,
    stableSubjectConfirmed: stable, ...(subjectKind === 'attribute' ? { subjectAttribute: attribute.trim() } : {}),
  }), retry: false, gcTime: 0, onSuccess: () => { setXml(''); preview.reset(); setReviewedRevision(undefined) },
    onSettled: refresh, meta: { skipGlobalErrorHandler: true } })
  const locked = preview.isPending || save.isPending || loadingFile
  const trusted = configuration?.idpCertificates ?? []
  const stale = !!reviewedRevision && revisionId !== reviewedRevision
  const reviewed = stale ? undefined : preview.data
  const certificates = [...(reviewed?.idpCertificates ?? []), ...trusted.filter(cert =>
    !reviewed?.idpCertificates?.some(imported => imported.fingerprint === cert.fingerprint))]
  const otherIssuer = !!configuration?.issuer && configuration.issuer !== reviewed?.issuer
  const removed = trusted.filter(cert => cert.fingerprint && !approved.includes(cert.fingerprint))
  const ready = reviewed && !otherIssuer && stable && approved.length > 0 && (subjectKind !== 'attribute' || !!attribute.trim())
  function clearApproval() {
    preview.reset()
    save.reset()
    setApproved([])
    setReviewedRevision(undefined)
    setStable(false)
    setFileError(false)
  }
  return <form className="space-y-4" onSubmit={e => { e.preventDefault(); if (ready && !locked) save.mutate() }}>
    <fieldset disabled={locked} className="min-w-0 space-y-3">
      <legend className="font-semibold">{t(`${ns}.import`)}</legend>
      <p className="text-sm text-muted-foreground">{t(`${ns}.importHint`)}</p>
      <Label htmlFor={id + '-upload'}>{t(`${ns}.file`)}</Label>
      <Input id={id + '-upload'} type="file" accept=".xml,application/xml,text/xml" onChange={async e => {
        const file = e.target.files?.[0]
        e.target.value = ''
        if (!file) return
        clearApproval()
        setXml('')
        if (file.size > 262144) { setFileError(true); return }
        setLoadingFile(true)
        try { setXml(await file.text()) } catch { setFileError(true) } finally { setLoadingFile(false) }
      }} />
      {fileError ? <p role="alert">{t(`${ns}.fileError`)}</p> : null}
      <Label htmlFor={id + '-xml'}>{t(`${ns}.xml`)}</Label>
      <Textarea id={id + '-xml'} rows={4} maxLength={262144} autoCapitalize="none" spellCheck={false} value={xml}
        className="font-mono text-xs" onChange={e => { clearApproval(); setXml(e.target.value) }} />
      <Button variant="outline" type="button" disabled={!xml.trim() || locked} onClick={() => {
        setApproved([]); setStable(false); setReviewedRevision(revisionId); save.reset()
        if (configuration?.issuer) {
          setSubjectKind(configuration.subjectAttribute ? 'attribute' : 'nameId')
          setAttribute(configuration.subjectAttribute || '')
        }
        preview.mutate()
      }}>
        {t(preview.isPending ? 'dialog.processing' : `${ns}.preview`)}
      </Button>
      {preview.isError ? <p role="alert" className="text-sm text-destructive">{t(`${ns}.previewError`)} {preview.error.message}</p> : null}
      {stale ? <p role="alert" className="text-sm text-destructive">{t(`${ns}.stale`)}</p> : null}
      {save.isSuccess ? <p role="status" className="text-sm">{t('organizationConnections.saved')}</p> : null}
    </fieldset>
    {reviewed ? <fieldset disabled={locked} className="min-w-0 space-y-3 border-t pt-4">
      <legend className="font-semibold">{t(`${ns}.verify`)}</legend>
      <dl className="grid gap-2 text-sm">
        <div><dt>{t(`${ns}.issuer`)}</dt><dd className="break-all font-mono">{reviewed.issuer}</dd></div>
        <div><dt>{t(`${ns}.sso`)}</dt><dd className="break-all font-mono">{reviewed.ssoUrl}</dd></div>
        {configuration?.ssoUrl && configuration.ssoUrl !== reviewed.ssoUrl ? <div><dt>{t(`${ns}.previousEndpoint`)}</dt><dd className="break-all font-mono">{configuration.ssoUrl}</dd></div> : null}
      </dl>
      {otherIssuer ? <p role="alert" className="text-destructive">{t(`${ns}.issuerChanged`)}</p> : null}
      <p className="text-sm text-muted-foreground">{t(`${ns}.approveHint`)}</p>
      {certificates.map(cert => cert.fingerprint ? <div key={cert.fingerprint} className="space-y-1">
        <label className="flex min-h-11 items-center gap-2 text-sm"><input type="checkbox" checked={approved.includes(cert.fingerprint)}
          aria-label={`${t(trusted.some(old => old.fingerprint === cert.fingerprint) ? `${ns}.retainCert` : `${ns}.addCert`)} ${cert.fingerprint}`}
          disabled={cert.revoked || (approved.length >= 2 && !approved.includes(cert.fingerprint))}
          onChange={e => { const fingerprint = cert.fingerprint; if (fingerprint) setApproved(e.target.checked ? [...approved, fingerprint] : approved.filter(f => f !== fingerprint)) }} />
          {t(trusted.some(old => old.fingerprint === cert.fingerprint) ? `${ns}.retainCert` : `${ns}.addCert`)}
        </label>
        <CertificateDetails certificate={cert} />
      </div> : null)}
      {removed.length > 0 ? <div className="text-sm"><p>{t(`${ns}.removed`)}</p>
        {removed.map(cert => <code key={cert.fingerprint} className="block break-all text-xs">{cert.fingerprint}</code>)}
      </div> : null}
      <Label htmlFor={id + '-kind'}>{t(`${ns}.subject`)}</Label>
      <select id={id + '-kind'} disabled={!!configuration?.issuer} value={subjectKind} onChange={e => { setSubjectKind(e.target.value); setStable(false) }}
        className="block max-w-full rounded-md border bg-background p-2 text-sm">
        <option value="nameId">NameID</option><option value="attribute">{t(`${ns}.signedAttribute`)}</option>
      </select>
      {subjectKind === 'attribute' ? <div><Label htmlFor={id + '-attribute'}>{t(`${ns}.attribute`)}</Label><Input id={id + '-attribute'}
        required maxLength={256} readOnly={!!configuration?.issuer} value={attribute} onChange={e => { setAttribute(e.target.value); setStable(false) }} /></div> : null}
      <label className="flex min-h-11 items-center gap-2 text-sm"><input type="checkbox" checked={stable} onChange={e => setStable(e.target.checked)} />
        {t(`${ns}.stable`)}</label>
      <Button type="submit" disabled={!ready || locked}>{t(save.isPending ? 'dialog.processing' : 'organizationConnections.saveDraft')}</Button>
      {save.error ? <p role="alert" className="text-sm text-destructive">{t(`${ns}.saveError`)} {save.error.message}</p> : null}
    </fieldset> : null}
  </form>
}
