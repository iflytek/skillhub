import { useId, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import { Pagination } from '@/shared/components/pagination'
import { ApiError } from '@/shared/lib/api-error'
import { Button } from '@/shared/ui/button'
import { Input } from '@/shared/ui/input'
import { Label } from '@/shared/ui/label'
import { Select, SelectContent, SelectGroup, SelectItem, SelectTrigger, SelectValue } from '@/shared/ui/select'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/shared/ui/table'

export function LdapError({ error, retry }: { error: unknown; retry?: () => void }) {
  const { t } = useTranslation()
  if (!error) return null
  const status = error instanceof ApiError ? error.status : undefined
  const trace = error instanceof ApiError ? error.requestId : undefined
  const key = status === 401 || status === 403 ? 'apiError.forbidden' : status === 409 ? 'ldapSync.reason.STALE'
    : status === 400 ? 'ldapSync.invalid' : status === 408 ? 'ldapSync.reason.TIMEOUT' : 'ldapSync.failed'
  return <div className="flex flex-wrap items-center gap-2">
    <p className="text-sm text-destructive [overflow-wrap:anywhere]" role="alert">
      {t(key)} {trace && t('ldapSync.trace', { trace })}
    </p>
    {retry && <Button type="button" variant="outline" size="sm" onClick={retry}>{t('organizations.retry')}</Button>}
  </div>
}

export function LdapSelect({ label, value, options, disabled, onChange }: {
  label: string; value: string; options: { value: string; label: string }[]; disabled?: boolean; onChange: (value: string) => void
}) {
  const id = useId()
  return <div className="flex min-w-0 flex-col gap-1.5">
    <Label htmlFor={id}>{label}</Label>
    <Select value={value} disabled={disabled} onValueChange={onChange}>
      <SelectTrigger id={id} className="min-w-0 [&>span]:truncate"><SelectValue /></SelectTrigger>
      <SelectContent className="max-w-[calc(100vw-2rem)]"><SelectGroup>
        {options.map((item) => <SelectItem key={item.value} value={item.value}>{item.label}</SelectItem>)}
      </SelectGroup></SelectContent>
    </Select>
  </div>
}

export type LdapRow = {
  id: string
  label: string
  category: string
  categoryLabel: string
  groups?: string[]
  detail?: ReactNode
  selectable?: boolean
  search?: string
}

type Selection = { ids: Set<string>; update: (ids: Set<string>) => void }
const pageSize = 20

export function LdapSelection({ rows, title, selection, disabled, children, groupLabels }: {
  rows: LdapRow[]; title: string; selection?: Selection; disabled?: boolean; children?: ReactNode; groupLabels?: Map<string, string>
}) {
  const { t } = useTranslation()
  const input = useId()
  const [query, setQuery] = useState('')
  const [group, setGroup] = useState('')
  const [category, setCategory] = useState('')
  const [selectedOnly, setSelectedOnly] = useState(false)
  const [page, setPage] = useState(0)
  const categories = new Map<string, string>()
  const groups = new Set<string>()
  const term = query.trim().toLocaleLowerCase()
  const filtered = rows.filter((row) => {
    categories.set(row.category, row.categoryLabel)
    row.groups?.forEach((id) => groups.add(id))
    return (!category || category === row.category) && (!group || row.groups?.includes(group))
      && (!selection || !selectedOnly || selection.ids.has(row.id))
      && (!term || row.label.toLocaleLowerCase().includes(term) || row.search?.toLocaleLowerCase().includes(term))
  })
  const total = Math.ceil(filtered.length / pageSize)
  const current = Math.max(0, Math.min(page, total - 1))
  const visible = filtered.slice(current * pageSize, (current + 1) * pageSize)
  const select = (items: LdapRow[], add = true) => {
    if (!selection) return
    const ids = new Set(selection.ids)
    for (const row of items) {
      if (!row.selectable) continue
      if (add) ids.add(row.id)
      else ids.delete(row.id)
    }
    selection.update(ids)
  }
  const reset = () => {
    setQuery('')
    setGroup('')
    setCategory('')
    setSelectedOnly(false)
    setPage(0)
  }
  const all = { value: '*', label: t('ldapSync.all') }
  return <div className="flex min-w-0 flex-col gap-3 text-sm [overflow-wrap:anywhere]">
    <div className="grid items-end gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={input}>{t('ldapSync.find')}</Label>
        <Input id={input} type="search" autoComplete="off" value={query} onChange={(event) => { setQuery(event.target.value); setPage(0) }} />
      </div>
      {(categories.size > 1 || category) && <LdapSelect label={t('ldapSync.kind')} value={category || '*'}
        options={[all, ...Array.from(categories, ([value, label]) => ({ value, label }))]}
        onChange={(value) => { setCategory(value === '*' ? '' : value); setPage(0) }} />}
      {(groups.size > 0 || group) && <LdapSelect label={t('namespaceEntitlements.group')} value={group ? `g:${group}` : '*'}
        options={[all, ...Array.from(groups, (id) => ({ value: `g:${id}`, label: groupLabels?.get(id) || id }))]}
        onChange={(value) => { setGroup(value.slice(2)); setPage(0) }} />}
    </div>
    <div className="flex flex-wrap items-center gap-2">
      <span role="status" className="tabular-nums">{t('ldapSync.matches', { page: visible.length, total: filtered.length })}
        {selection && <> · {t('ldapSync.selected', { count: selection.ids.size })}</>}
      </span>
      {selection && <>
        <Button type="button" size="sm" variant="outline" disabled={disabled || !visible.some((row) => row.selectable)} onClick={() => select(visible)}>
          {t('ldapSync.page', { count: visible.filter((row) => row.selectable).length })}
        </Button>
        <Button type="button" size="sm" variant="outline" className="h-auto min-h-7 whitespace-normal" disabled={disabled || !filtered.some((row) => row.selectable)} onClick={() => select(filtered)}>
          {t('ldapSync.matching', { count: filtered.filter((row) => row.selectable).length })}
        </Button>
        <Button type="button" size="sm" variant="ghost" disabled={disabled || !selection.ids.size} onClick={() => { selection.update(new Set()); setSelectedOnly(false) }}>
          {t('ldapSync.clear')}
        </Button>
        <label className="flex min-h-8 items-center gap-2"><input type="checkbox" checked={selectedOnly}
          onChange={(event) => { setSelectedOnly(event.target.checked); setPage(0) }} />{t('ldapSync.selectedOnly')}</label>
      </>}
      {(term || group || category || selectedOnly) && <Button type="button" size="sm" variant="ghost" onClick={reset}>{t('ldapSync.reset')}</Button>}
    </div>
    {children}
    {visible.length ? <Table aria-label={title} className="min-w-[26rem] table-fixed">
      <TableHeader><TableRow>
        <TableHead scope="col">{title}</TableHead><TableHead scope="col">{t('ldapSync.kind')}</TableHead>
        <TableHead scope="col">{t('ldapSync.details')}</TableHead>
      </TableRow></TableHeader>
      <TableBody>{visible.map((row) => <TableRow key={row.id} data-state={selection?.ids.has(row.id) ? 'selected' : undefined}>
        <TableCell>{selection ? <label className="flex min-h-8 items-center gap-2">
          <input type="checkbox" className="size-4 shrink-0" disabled={disabled || !row.selectable} checked={selection.ids.has(row.id)}
            onChange={(event) => select([row], event.target.checked)} /><span dir="auto">{row.label}</span>
        </label> : <span dir="auto">{row.label}</span>}</TableCell>
        <TableCell>{row.categoryLabel}</TableCell><TableCell>{row.detail}</TableCell>
      </TableRow>)}</TableBody>
    </Table> : <p className="text-muted-foreground">{t('organizationDirectoryEmployees.noMatches')}</p>}
    {total > 1 && <Pagination compact page={current} totalPages={total} onPageChange={setPage} />}
  </div>
}
