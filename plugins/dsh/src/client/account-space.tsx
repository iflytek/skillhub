import { useEffect, useId, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { Translate } from '@deepseek-ai/dsh-client-ui-slots';
import { AccountDialog, AccountError, AccountSelect, roleLabels, namespaceStatusLabels, namespaceTypeLabels, valueOf, visibilityLabels, type AccountRemote } from './account-common.js';
import type { AccountMember, AccountNamespace, EditableRole, MemberCandidate, MemberMutation, OwnedSkill } from '../host/account-types.js';
import { invalidateRegistrySkill } from './read-cache.js';
import { Badge, Button, Input, Tabs, TabsList, TabsTrigger, TabsContent } from './ui.js';
import { useT } from './use-t.js';
import { zhT } from './strings.js';

type Action = { type: 'add' } | { type: 'role' | 'remove'; member: AccountMember } | { type: 'delete'; skill: OwnedSkill };
function skillStatusLabels(t: Translate = zhT): Record<string, string> {
  return { ACTIVE: t('skillhub.account.skillStatusActive'), HIDDEN: t('skillhub.account.skillStatusHidden'), ARCHIVED: t('skillhub.account.skillStatusArchived') };
}
interface Props { source: string; remote: AccountRemote; revision: string; space: AccountNamespace; handle: string; upload(skill?: OwnedSkill): void; open(slug: string, version: string, skillId?: number, versionId?: number): void }

export function SpacePage({ source, remote, revision, space, handle, upload, open }: Props) {
  const t = useT();
  const team = space.type === 'TEAM';
  const canManage = team && space.status === 'ACTIVE' && ['ADMIN', 'OWNER'].includes(space.currentUserRole);
  const restrictionId = useId();
  const restriction = canManage ? undefined : space.status !== 'ACTIVE'
    ? t('skillhub.account.namespaceNoManage', { status: namespaceStatusLabels(t)[space.status] ?? t('skillhub.account.currentStatus') })
    : t('skillhub.account.memberRestriction');
  const [section, setSection] = useState<'skills' | 'members'>('skills');
  const [skillView, setSkillView] = useState<'owned' | 'team'>(team ? 'team' : 'owned');
  const tab = section === 'members' ? 'members' : skillView;
  const heading = useRef<HTMLHeadingElement>(null);
  const membersTab = useRef<HTMLButtonElement>(null);
  const afterChangeFocus = useRef<HTMLElement | null>(null);
  useEffect(() => { heading.current?.focus(); }, [space.slug]);
  const [page, setPage] = useState(0);
  const [cursors, setCursors] = useState(['']);
  const [action, setAction] = useState<Action>();
  const [notice, setNotice] = useState('');
  const [search, setSearch] = useState('');
  const [keyword, setKeyword] = useState('');
  const [selected, setSelected] = useState<MemberCandidate>();
  const [role, setRole] = useState<EditableRole>('MEMBER');
  const client = useQueryClient();
  const submitting = useRef(false);
  const ns = space.slug;
  const owned = useQuery({ queryKey: ['account-owned', revision, ns, page], enabled: tab === 'owned', retry: false,
    queryFn: async ({ signal }) => valueOf(await remote.accountOwned(revision, ns, page, signal)) });
  const roster = useQuery({ queryKey: ['account-members', revision, ns, page], enabled: tab === 'members' && team, retry: false,
    queryFn: async ({ signal }) => valueOf(await remote.accountMembers(revision, ns, page, signal)) });
  const skills = useQuery({ queryKey: ['account-team', revision, ns, cursors[page]], enabled: tab === 'team' && team, retry: false,
    queryFn: async ({ signal }) => valueOf(await remote.accountTeam(revision, ns, cursors[page] ?? '', signal)) });
  const candidates = useQuery({ queryKey: ['account-candidates', revision, ns, keyword], enabled: canManage && action?.type === 'add' && keyword.length >= 2,
    retry: false, queryFn: async ({ signal }) => valueOf(await remote.accountCandidates(revision, ns, keyword, signal)) });
  const change = useMutation({ mutationKey: ['account-write', revision], retry: false, networkMode: 'always', mutationFn: async () => {
    if (!action) throw new Error(t('skillhub.account.chooseActionFirst'));
    const signal = new AbortController().signal;
    if (action.type === 'delete') return valueOf(await remote.deleteAccountSkill(revision, ns, action.skill.id, action.skill.slug, signal));
    if (!canManage) throw new Error(t('skillhub.account.roleCannotManageMembers'));
    let command: MemberMutation;
    if (action.type === 'add' && selected) command = { action: 'add', userId: selected.userId, role };
    else if (action.type === 'role') command = { action: 'role', userId: action.member.userId, role };
    else if (action.type === 'remove') command = { action: 'remove', userId: action.member.userId };
    else throw new Error(t('skillhub.account.chooseMemberFirst'));
    return valueOf(await remote.changeAccountMember(revision, ns, command, signal));
  }, onSuccess: () => {
    afterChangeFocus.current = action?.type === 'delete' ? heading.current : membersTab.current;
    setNotice(action?.type === 'add' ? t('skillhub.account.memberAdded', { userId: selected?.userId }) : t('skillhub.account.changesSaved'));
    setAction(undefined);
    if (action?.type === 'delete') invalidateRegistrySkill(client, revision, ns, action.skill.slug);
    else void client.invalidateQueries({ predicate: q => String(q.queryKey[0]).startsWith('account-') && q.queryKey.includes(revision) });
  }, onSettled: () => { submitting.current = false; } });
  function submitChange() {
    if (submitting.current) return;
    submitting.current = true;
    change.mutate();
  }
  function show(a: Action) {
    afterChangeFocus.current = null;
    change.reset(); setSearch(''); setKeyword(''); setSelected(undefined); setNotice('');
    setRole(a.type === 'role' && a.member.role === 'ADMIN' ? 'ADMIN' : 'MEMBER'); setAction(a);
  }
  const result = tab === 'owned' ? owned : tab === 'team' ? skills : roster;
  const more = tab === 'team' ? !!skills.data?.nextCursor : (page + 1) * 20 < ((tab === 'owned' ? owned.data : roster.data)?.total ?? 0);
  function selectSection(value: typeof section) {
    setSection(value); setNotice(''); setPage(0); setCursors(['']);
  }
  return <section className="astron-sh-namespace">
    <header className="astron-sh-namespace-heading"><div><div className="astron-sh-namespace-title"><h1 ref={heading} tabIndex={-1}>@{ns}</h1><Badge variant={space.status === 'ACTIVE' ? 'neutral' : 'warning'}>{namespaceStatusLabels(t)[space.status] ?? t('skillhub.account.statusUnknown')}</Badge></div><p>{space.displayName} · {namespaceTypeLabels(t)[space.type] ?? t('skillhub.account.namespace')} · {t('skillhub.account.currentRole')}{roleLabels(t)[space.currentUserRole]}</p></div>
      <div className="astron-sh-account-row-actions">{team && <Button onClick={() => { selectSection('members'); membersTab.current?.focus(); }}>{t('skillhub.account.memberManagement')}</Button>}
      {space.status === 'ACTIVE' && space.type !== 'CATALOG' && <Button variant="default" onClick={() => upload()}>{t('skillhub.account.uploadSkill')}</Button>}</div></header>
    {space.status !== 'ACTIVE' && <p id={restrictionId} className="astron-sh-namespace-notice" role="note">{restriction}</p>}
    {space.status === 'ACTIVE' && space.type === 'CATALOG' && <p className="astron-sh-namespace-notice" role="note">{t('skillhub.account.catalogNoUpload')}</p>}
    <Tabs value={section} onValueChange={value => selectSection(value as typeof section)}>
    <TabsList className="astron-sh-namespace-tabs" aria-label={t('skillhub.account.spaceContent')}><TabsTrigger value="skills">{t('skillhub.account.skills')}</TabsTrigger>{team && <TabsTrigger ref={membersTab} value="members">{t('skillhub.account.members')}</TabsTrigger>}</TabsList>
    <TabsContent key={section} value={section} className="astron-sh-namespace-panel">
    <header className="astron-sh-namespace-section-heading"><div><h2>{tab === 'members' ? t('skillhub.account.spaceMembers') : tab === 'owned' ? t('skillhub.account.myUploads') : t('skillhub.account.installableSkills')}</h2>
      <p>{tab === 'members' ? roster.data && !roster.isError ? t('skillhub.account.memberCountById', { count: roster.data.total }) : t('skillhub.account.viewMembersRoles') : tab === 'owned' ? t('skillhub.account.myUploadsDescription') : t('skillhub.account.installableSkillsDescription')}</p></div>
      {tab === 'members' ? <Button variant="default" disabled={!canManage} title={restriction} aria-describedby={restriction ? restrictionId : undefined} onClick={() => show({ type: 'add' })}>{t('skillhub.account.addMember')}</Button> : team && <div className="astron-sh-namespace-view" role="group" aria-label={t('skillhub.account.skillScope')}>{([['team', t('skillhub.account.installableSkills')], ['owned', t('skillhub.account.myUploads')]] as const).map(([value, label]) => <Button key={value} size="sm" variant={skillView === value ? 'default' : 'ghost'} aria-pressed={skillView === value} onClick={() => { setSkillView(value); setNotice(''); setPage(0); setCursors(['']); }}>{label}</Button>)}</div>}
    </header>
    {tab === 'members' && space.status === 'ACTIVE' && !canManage && <p id={restrictionId} className="astron-sh-namespace-notice" role="note">{restriction}</p>}
    {notice && <p className="astron-sh-namespace-notice" role="status">{notice}</p>}
    {(result.isPending || !result.isError && !result.data?.items.length) && <p className="astron-sh-namespace-empty" role="status">{result.isPending ? t('skillhub.account.loading') : tab === 'members' ? t('skillhub.account.noMembers') : tab === 'owned' ? t('skillhub.account.noOwnedSkills') : t('skillhub.account.noInstallableSkills')}</p>}
    <AccountError error={result.error} retry={() => { void result.refetch(); }} />
    {!result.isError && tab === 'owned' && !!owned.data?.items.length && <ul className="astron-sh-namespace-list" aria-label={t('skillhub.account.myUploads')}>{owned.data.items.map(skill => <li className="astron-sh-namespace-list-row" key={skill.id}>
      <div className="astron-sh-namespace-identity"><strong>{skill.displayName || skill.slug}</strong><p>{skill.slug} · {visibilityLabels(t)[skill.visibility]} · {skillStatusLabels(t)[skill.status] ?? t('skillhub.account.statusUnknown')}{!skill.publishedVersion && ` · ${t('skillhub.account.noPublishedVersion')}`}</p></div><div className="astron-sh-account-row-actions">
      {skill.publishedVersion && <Button onClick={() => open(skill.slug, skill.publishedVersion!.version, skill.id, skill.publishedVersion!.id)}>{t('skillhub.account.view')}</Button>}
      {space.status === 'ACTIVE' && space.type !== 'CATALOG' && <Button onClick={() => upload(skill)}>{t('skillhub.account.uploadNewVersion')}</Button>}
      <Button size="sm" onClick={() => show({ type: 'delete', skill })}>{t('skillhub.account.delete')}</Button></div></li>)}</ul>}
    {!result.isError && tab === 'team' && !!skills.data?.items.length && <ul className="astron-sh-namespace-list" aria-label={t('skillhub.account.installableSkills')}>{skills.data.items.map(skill => <li className="astron-sh-namespace-list-row" key={skill.versionId}><div className="astron-sh-namespace-identity"><strong>{skill.slug}</strong><p>@{ns} · v{skill.version}</p></div><Button size="sm" onClick={() => open(skill.slug, skill.version, undefined, skill.versionId)}>{t('skillhub.account.viewSkill')}</Button></li>)}</ul>}
    {!result.isError && tab === 'members' && !!roster.data?.items.length && <div className="astron-sh-namespace-member-table">
      <div className="astron-sh-namespace-member-header" aria-hidden="true"><span>{t('skillhub.account.members')}</span><span>{t('skillhub.account.role')}</span><span>{t('skillhub.account.action')}</span></div>
      <ul className="astron-sh-namespace-members" aria-label={t('skillhub.account.spaceMembers')}>{roster.data.items.map(member => <li key={member.userId} className="astron-sh-namespace-member-row"><div className="astron-sh-namespace-identity"><strong>{member.displayName || member.userId}{member.userId === handle && <span className="astron-sh-namespace-self">{t('skillhub.account.self')}</span>}</strong><p className="astron-sh-namespace-user-id">{member.userId}</p></div>
      <Badge variant="neutral">{roleLabels(t)[member.role]}</Badge><div className="astron-sh-account-row-actions">{member.role === 'OWNER' ? <span className="astron-sh-namespace-protected">{t('skillhub.account.ownerProtected')}</span> : <><Button size="sm" disabled={!canManage} title={restriction} aria-describedby={restriction ? restrictionId : undefined} onClick={() => show({ type: 'role', member })}>{t('skillhub.account.changeRole')}</Button><Button size="sm" variant="destructive" disabled={!canManage} title={restriction} aria-describedby={restriction ? restrictionId : undefined} onClick={() => show({ type: 'remove', member })}>{t('skillhub.account.remove')}</Button></>}</div></li>)}</ul></div>}
    {(page > 0 || more) && <nav className="astron-sh-namespace-pagination" aria-label={t('skillhub.account.pagination')}><Button disabled={!page} onClick={() => setPage(page - 1)}>{t('skillhub.account.previousPage')}</Button><span>{t('skillhub.account.pageNumber', { page: page + 1 })}</span><Button disabled={!more} onClick={() => {
      if (tab === 'team' && skills.data?.nextCursor) setCursors([...cursors.slice(0, page + 1), skills.data.nextCursor]); setPage(page + 1);
    }}>{t('skillhub.account.nextPage')}</Button></nav>}
    </TabsContent></Tabs>
    {action && <AccountDialog close={() => setAction(undefined)} busy={change.isPending} returnFocus={() => afterChangeFocus.current}
      title={{ add: t('skillhub.account.addMember'), role: t('skillhub.account.changeRole'), remove: t('skillhub.account.removeMember'), delete: t('skillhub.account.deleteSkill') }[action.type]}
      actions={<Button variant={action.type === 'remove' || action.type === 'delete' ? 'destructive' : 'default'} disabled={change.isPending || change.isError || (action.type === 'add' && !selected) || (action.type === 'role' && action.member.role === role)} onClick={submitChange}>{change.isPending ? t('skillhub.account.submitting') : { add: t('skillhub.account.confirmAdd'), role: t('skillhub.account.saveRole'), remove: t('skillhub.account.removeMember'), delete: t('skillhub.account.deleteSkill') }[action.type]}</Button>}
      description={action.type === 'delete' ? t('skillhub.account.deleteSkillDescription', { source, ns, slug: action.skill.slug, id: action.skill.id }) : action.type === 'add' ? t('skillhub.account.addMemberDescription', { ns }) : t('skillhub.account.memberIdentity', { ns, name: action.member.displayName || action.member.userId, userId: action.member.userId })}>
      {action.type === 'remove' && <p>{t('skillhub.account.removeMemberDescription')}</p>}
      {action.type === 'add' && <><form className="astron-sh-account-search" onSubmit={event => { event.preventDefault(); setKeyword(search.trim()); }}>
        <label>{t('skillhub.account.searchByNicknameEmail')}<Input autoFocus disabled={change.isPending} value={search} onChange={event => { setSearch(event.target.value); setSelected(undefined); setKeyword(''); }} /></label>
        <Button type="submit" disabled={change.isPending || search.trim().length < 2}>{t('skillhub.account.search')}</Button></form>
        {!!keyword && <><AccountError error={candidates.error} retry={() => { void candidates.refetch(); }} />
          {candidates.isFetching ? <p>{t('skillhub.account.searching')}</p> : !candidates.isError && !candidates.data?.length && <p>{t('skillhub.account.noCandidates')}</p>}
          {!!candidates.data?.length && <div className="astron-sh-account-candidates" role="group" aria-label={t('skillhub.account.searchResults')}>{candidates.data.map(user => <Button className="astron-sh-account-candidate" key={user.userId} disabled={change.isPending} aria-pressed={selected?.userId === user.userId} onClick={() => setSelected(user)}><strong>{user.displayName || user.userId}</strong><span>{user.userId}{user.email && ` · ${user.email}`}</span></Button>)}</div>}</>}
      </>}
      {(action.type === 'add' || action.type === 'role') && <label>{t('skillhub.account.memberRole')}<AccountSelect label={t('skillhub.account.memberRole')} disabled={change.isPending} value={role} onValueChange={v => setRole(v as EditableRole)} options={[{ value: 'MEMBER', label: t('skillhub.account.roleMember') },{ value: 'ADMIN', label: t('skillhub.account.roleAdmin') }]} /></label>}
      {action.type === 'role' && action.member.userId === handle && role === 'MEMBER' && <p>{t('skillhub.account.loseMemberPermission')}</p>}
      <AccountError error={change.error} />
    </AccountDialog>}
  </section>;
}
