import { useEffect, useId, useRef, useState, type DragEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { AccountNamespace, OwnedSkill, UploadReceipt, Visibility } from '../host/account-types.js';
import { AccountDialog, AccountError, AccountSelect, valueOf, visibilityLabels, type AccountRemote } from './account-common.js';
import { catalogError } from './catalog-error.js';
import { encodePackage, MAX_TRANSFER_BYTES } from './package-transfer.js';
import { Button } from './ui.js';
import { invalidateRegistrySkill } from './read-cache.js';
import { Icon } from './skill-card.js';
import { useT } from './use-t.js';

class UploadRejected extends Error {}

export function UploadSkill({ remote, revision, spaces, initial, row, close, spacesLoading, spacesError, retrySpaces }: {
  remote: AccountRemote; revision: string; spaces: AccountNamespace[]; initial?: string; row?: OwnedSkill; close(): void;
  spacesLoading?: boolean; spacesError?: Error | null; retrySpaces?: () => void;
}) {
  const t = useT();
  const available = spaces.filter(ns => ns.status === 'ACTIVE' && ns.type !== 'CATALOG');
  const [chosenSpace, setSpace] = useState(initial);
  const space = chosenSpace ?? available[0]?.slug ?? '';
  const [file, setFile] = useState<File>();
  const [fileError, setFileError] = useState<Error | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const picker = useRef<HTMLButtonElement>(null);
  const fileId = useId();
  const dragDepth = useRef(0);
  const [dragging, setDragging] = useState(false);
  const [selection, setSelection] = useState(0);
  const [chosen, setChosen] = useState<Visibility>();
  const [receipt, setReceipt] = useState<UploadReceipt>();
  const [confirm, setConfirm] = useState(false);
  const confirmationVersion = useRef(0);
  const submitting = useRef(false);
  const [closedWrite, setClosedWrite] = useState(false);
  const client = useQueryClient();
  const target = useQuery({
    queryKey: ['account-upload', revision, space, selection],
    enabled: !!file && available.some(ns => ns.slug === space) && !receipt,
    retry: false, gcTime: 0, refetchOnWindowFocus: false, refetchOnMount: 'always',
    queryFn: async ({ signal }) => {
      if (!file || !file.size || file.size > MAX_TRANSFER_BYTES) throw new Error(t('skillhub.account.chooseZipUnder8MiB'));
      const archive = encodePackage(new Uint8Array(await file.arrayBuffer()));
      const result = valueOf(await remote.inspectUpload(revision, space, archive, signal));
      if (row && row.id !== result.existing?.id) throw new Error(t('skillhub.account.packageMismatch'));
      return { archive, result };
    },
  });
  const visibility = chosen ?? target.data?.result.existing?.visibility ?? 'PRIVATE';
  const upload = useMutation({ mutationKey: ['account-write', revision], retry: false, networkMode: 'always', mutationFn: async () => {
    if (!target.data || target.isError || !available.some(ns => ns.slug === space)) throw new Error(t('skillhub.account.reselectUploadTarget'));
    const result = await remote.publishUpload(revision, space, target.data.archive, visibility, target.data.result, new AbortController().signal);
    if (!result.ok && result.error.code === 'skillhub/registry-error') {
      const details = result.error.details;
      // A timeout or interrupted response still requires checking whether the write completed.
      if (details && typeof details === 'object' && 'status' in details
        && typeof details.status === 'number' && [400, 403, 409, 429].includes(details.status)) {
        throw new UploadRejected(catalogError(result.error).message);
      }
    }
    return valueOf(result);
  }, onSuccess: result => { setReceipt(result); invalidateRegistrySkill(client, revision, result.namespace, result.slug); },
  onError: error => {
    setConfirm(false);
    if (error.name === 'UploadTargetChanged') {
      setChosen(undefined);
      void target.refetch();
    } else if (!(error instanceof UploadRejected)) setClosedWrite(true);
  }, onSettled: () => { submitting.current = false; } });
  const status = useQuery({ queryKey: ['account-version', revision, receipt?.namespace, receipt?.slug, receipt?.version],
    enabled: !!receipt, retry: false, queryFn: async ({ signal }) => valueOf(await remote.uploadStatus(revision, receipt!.namespace, receipt!.slug, receipt!.version, signal)) });
  useEffect(() => {
    if (receipt && status.data?.status === 'PUBLISHED') invalidateRegistrySkill(client, revision, receipt.namespace, receipt.slug);
  }, [client, receipt, revision, status.data?.status]);
  function selectFiles(files?: File[]) {
    if (upload.isPending) return;
    const selected = files?.[0];
    const error = files && files.length !== 1 ? t('skillhub.account.oneZipAtATime')
      : selected && !/\.zip$/i.test(selected.name) ? t('skillhub.account.chooseZipFormat')
      : selected && (!selected.size || selected.size > MAX_TRANSFER_BYTES) ? t('skillhub.account.chooseNonEmptyZip') : undefined;
    setFile(error ? undefined : selected); setFileError(error ? new Error(error) : null);
    setSelection(v => v + 1); setChosen(undefined); resetConfirmation();
    dragDepth.current = 0; setDragging(false);
  }
  function preventFileNavigation(event: DragEvent) {
    if (event.dataTransfer.types.includes('Files')) event.preventDefault();
  }
  function resetConfirmation() {
    confirmationVersion.current++; setConfirm(false);
  }
  const fileDescription = `${fileId}-help${fileError ? ` ${fileId}-error` : ''}`;
  return <div onDragOver={preventFileNavigation} onDrop={preventFileNavigation}><AccountDialog title={receipt ? t('skillhub.account.uploaded') : t('skillhub.account.uploadSkill')} busy={upload.isPending} close={close}
    description={receipt ? `@${receipt.namespace}/${receipt.slug} · ${receipt.version} · ${visibilityLabels(t)[receipt.visibility]}` : t('skillhub.account.uploadDescription')}
    actions={!spacesLoading && !spacesError && !receipt && <Button variant="default" disabled={!target.data || target.isFetching || target.isError || upload.isPending || closedWrite}
      onClick={async () => {
        if (confirm) {
          if (!submitting.current) { submitting.current = true; upload.mutate(); }
          return;
        }
        const version = confirmationVersion.current;
        const current = await target.refetch();
        if (!current.isSuccess || version !== confirmationVersion.current) return;
        if (JSON.stringify(current.data.result) !== JSON.stringify(target.data?.result)) setChosen(undefined);
        setConfirm(true);
      }}>{upload.isPending ? t('skillhub.account.uploading') : confirm ? t('skillhub.account.confirmUpload') : t('skillhub.account.reviewUpload')}</Button>}>
    {spacesLoading ? <p role="status">{t('skillhub.account.loadingTargetNamespaces')}</p> : spacesError ? <AccountError error={spacesError} retry={retrySpaces} /> : receipt ? <section className="astron-sh-account-summary"><p role="status">{status.isError ? t('skillhub.account.uploadedStatusUnknown') : status.data?.status ?? t('skillhub.account.loadingVersionStatus')}</p>
      <Button onClick={() => { void status.refetch(); }}>{t('skillhub.account.refreshVersionStatus')}</Button></section> : <>
      <label>{t('skillhub.account.targetNamespace')}<AccountSelect label={t('skillhub.account.targetNamespace')} disabled={!!row || upload.isPending} value={space} options={available.map(ns => ({ value: ns.slug, label: ns.displayName + ' · @' + ns.slug }))}
        onValueChange={v => { setSpace(v); setChosen(undefined); resetConfirmation(); }} /></label>
      {!available.length && <p>{t('skillhub.account.noUploadableNamespace')}</p>}
      <div className="astron-sh-upload-field"><label htmlFor={fileId}>{t('skillhub.account.skillPackage')}</label>
        <input ref={fileInput} id={fileId} type="file" hidden accept=".zip,application/zip" disabled={upload.isPending} aria-describedby={fileDescription} aria-invalid={!!fileError}
          onChange={event => { if (event.currentTarget.files?.length) selectFiles(Array.from(event.currentTarget.files)); event.currentTarget.value = ''; }} />
        <Button ref={picker} className="astron-sh-upload-dropzone" type="button" disabled={upload.isPending} aria-label={file ? t('skillhub.account.replacePackageFile') : t('skillhub.account.choosePackageFile')} aria-describedby={fileDescription} aria-invalid={!!fileError} data-dragging={dragging && !upload.isPending}
          onClick={() => fileInput.current?.click()}
          onDragEnter={event => { if (!upload.isPending && event.dataTransfer.types.includes('Files')) { event.preventDefault(); dragDepth.current++; setDragging(true); } }}
          onDragLeave={() => { dragDepth.current = Math.max(0, dragDepth.current - 1); if (!dragDepth.current) setDragging(false); }}
          onDragOver={event => { event.preventDefault(); event.dataTransfer.dropEffect = !upload.isPending && event.dataTransfer.types.includes('Files') ? 'copy' : 'none'; }}
          onDrop={event => { event.preventDefault(); dragDepth.current = 0; setDragging(false); if (event.dataTransfer.types.includes('Files')) selectFiles(Array.from(event.dataTransfer.files)); }}>
          <Icon name="upload" /><strong>{dragging && !upload.isPending ? t('skillhub.account.releaseToChoose') : t('skillhub.account.dropZipHere')}</strong><span className="astron-sh-upload-picker-label">{file ? t('skillhub.account.replaceFile') : t('skillhub.account.chooseFile')}</span>
        </Button>
        <span id={`${fileId}-help`} className="astron-sh-account-hint">{t('skillhub.account.dropHint')}</span>
        {file && <div className="astron-sh-upload-file"><Icon name="file" /><div role="status"><strong>{file.name}</strong><span>{file.size < 1024 ? `${file.size} B` : file.size < 1024 * 1024 ? `${(file.size / 1024).toFixed(1)} KiB` : `${(file.size / 1024 / 1024).toFixed(2)} MiB`}</span></div><Button size="sm" type="button" disabled={upload.isPending} onClick={() => { selectFiles(); picker.current?.focus(); }}>{t('skillhub.account.removeFile')}</Button></div>}
        <AccountError id={`${fileId}-error`} error={fileError} />
      </div>
      <label>{t('skillhub.account.visibility')}<AccountSelect label={t('skillhub.account.visibility')} value={visibility} disabled={!target.data || upload.isPending}
        options={Object.entries(visibilityLabels(t)).map(([value, label]) => ({ value, label }))}
        onValueChange={v => { setChosen(v as Visibility); resetConfirmation(); }} /></label>
      <AccountError error={target.error} retry={() => { void target.refetch(); }} />
      {target.isFetching && <p role="status">{t('skillhub.account.verifyingTargetSkill')}</p>}
      {confirm && target.data && <section className="astron-sh-account-summary" aria-label={t('skillhub.account.confirmUploadTarget')}><strong>@{space}/{target.data.result.slug}</strong>
        <p>{target.data.result.existing && target.data.result.existing.visibility !== visibility
          ? t('skillhub.account.visibilityChange', { from: visibilityLabels(t)[target.data.result.existing.visibility], to: visibilityLabels(t)[visibility] }) : visibilityLabels(t)[visibility]}</p>
        <p>{t('skillhub.account.unpublishedReplaced')}</p></section>}
      <AccountError error={upload.error} />
      {closedWrite && <p>{t('skillhub.account.verifyResultElsewhere')}</p>}
    </>}
  </AccountDialog></div>;
}
