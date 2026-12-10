import type { NativeOperation } from './generated/native-contract.js';
export type TabMode = 'auto' | 'show' | 'hide';
export interface HostExecutePlanRequest { planId: string; requestKey: string }
export interface HostRecoveryRequest { operationId: string; hostInstanceId: string }
export interface HostCompatibility {
  dependencyBaseline: 'matched' | 'unverified';
  candidateDshVersion: string;
  localWritesAllowed: boolean;
}
export interface UpgradePlanView {
  hostInstanceId: string;
  status: 'ready' | 'unchanged' | 'blocked';
  reason: string;
  planId: string | null;
  expiresAt: string | null;
  currentVersion: string;
  candidateVersion: string | null;
  targets: { scope: 'user' | 'project'; path: string }[];
}
export type { NativeOperation, NativeInstallAcceptance } from './generated/native-contract.js';

export interface HostInstallRequest {
  detailToken: string;
  targetToken: string;
  requestKey: string;
  hostInstanceId: string;
  mode: 'new' | 'retry';
  initiatedFrom: 'plaza' | 'conversation';
}

export interface SkillHubConfig {
  registryUrl: string;
  discoveryEnabled?: boolean;
  savedRegistries?: { name: string; url: string }[];
  detailTabs: { versions: TabMode; securityAudit: TabMode; reviews: TabMode };
}

export interface CatalogContext {
  sourceRevision: string;
  accountClearFailed?: boolean;
  registryUrl: string;
  configured: boolean;
  detailTabs: { versions: TabMode; securityAudit: TabMode; reviews: TabMode };
}

export interface SkillList {
  items: { namespace: string; slug: string; latestVersion: string; summary: string;
    displayName?: string; downloadCount?: number; starCount?: number; ratingAvg?: number; ratingCount?: number }[];
  total: number;
  returned: number;
  limit: number;
}

/** Local display snapshot; identity excludes versions and grants no install authority. */
export interface FavoriteSkill {
  namespace: string;
  slug: string;
  displayName?: string;
  summary?: string;
}
export interface FavoriteList { items: FavoriteSkill[] }
export interface FavoriteVersion { namespace: string; slug: string; version: string }

export interface CatalogLabel { slug: string; type: 'RECOMMENDED' | 'PRIVILEGED'; displayName: string }
export interface CatalogLabels { available: boolean; items: CatalogLabel[] }

export type CatalogSort = 'newest' | 'downloads' | 'rating';
export interface CatalogPageResult {
  items: SkillList['items'];
  total: number;
  page: number;
  size: number;
  hasMore: boolean;
  mode: 'paged' | 'limited';
}

/** Read-only fixed-version content; it is not an installation authorization. */
export interface SkillDetail {
  skillId?: number;
  webUrl?: string | null;
  detailToken: string;
  title: string;
  summary: string;
  downloadCount?: number;
  starCount?: number;
  ratingAvg?: number;
  ratingCount?: number;
  tabs: { versions: ModuleAvailability; securityAudit: ModuleAvailability; reviews: ModuleAvailability };
  namespace: string;
  slug: string;
  version: string;
  versionId: number;
  documentation: { state: 'ready'; content: string }
    | { state: 'error'; reason: string; retryable: boolean };
}

export interface ConversationDetail extends SkillDetail { selectionRef: string }

export interface SkillFileEntry { path: string; size: number; contentType: string | null }
export type SkillFileList = { state: 'ready'; items: SkillFileEntry[] }
  | { state: 'unsupported'; items: [] };
export type SkillFilePreview = { state: 'text'; path: string; content: string }
  | { state: 'too-large'; path: string; limitBytes: number }
  | { state: 'binary' | 'unreadable'; path: string };

export interface InstallationTargetList {
  hostInstanceId: string;
  targets: { targetToken: string; scope: 'user' | 'project' }[];
  unavailable: ('user' | 'project')[];
}

/** Controlled, path-free reasons for refusing a native composer handoff. */
export type SkillUseBlockReason = 'installation-unverified' | 'operation-pending' | 'shared-installation'
  | 'files-changed' | 'skill-unavailable' | 'skill-shadowed' | 'user-invocation-disabled'
  | 'unsupported-name' | 'host-unavailable' | 'installation-disabled';

export type { SkillExamples, SkillExample } from './generated/native-contract.js';
export type SkillUsePreparation = { status: 'ready'; name: string; version: string; scope: 'user' | 'project'; examples: import('./generated/native-contract.js').SkillExamples }
  | { status: 'blocked'; reason: SkillUseBlockReason };

export type SkillUseSelection = { status: 'ready'; itemKey: string }
  | { status: 'blocked'; reason: 'no-installation' | 'no-usable-installation' | 'selection-unverified'
    | 'multiple-usable-installations' | 'selection-timeout' };

export interface InstalledSkillList {
  items: { itemKey: string; sourceKind?: 'local-import'; registry?: string; currentSource?: boolean; locationKey?: string; namespace: string; slug: string; version: string; scope: 'user' | 'project';
    /** Optional local frontmatter for display only; never used for selection or authorization. */
    displayName?: string; summary?: string;
    state: 'present' | 'missing' | 'metadata-invalid' | 'mismatch' | 'unreadable'; installationState?: 'enabled' | 'disabled' }[];
  /** Completeness of the inventory projection; unavailable roots are reported independently. */
  complete: boolean;
  issues: string[];
  unavailable: ('user' | 'project')[];
}

/** Search-time current-Registry records in approved DSH roots; not discovery or integrity proof. */
export interface SearchInstallationStatus {
  checkedAt: string;
  complete: boolean;
  unavailable: ('user' | 'project')[];
  records: { scope: 'user' | 'project'; version: string;
    state: 'present' | 'missing' | 'metadata-invalid' | 'mismatch' | 'unreadable'; installationState?: 'enabled' | 'disabled' }[];
}

export interface InstalledSkillDetail {
  item: InstalledSkillList['items'][number];
  content: { state: 'ready'; detail: SkillDetail } | { state: 'local-only'; reason: string };
}

export interface InstalledUpdateCheck {
  state: 'upgradable' | 'current' | 'blocked' | 'unavailable';
  currentVersion: string;
  candidateVersion: string | null;
  reason: string;
  checkedAt: string;
}

export interface UninstallPlanView {
  hostInstanceId: string;
  status: 'ready' | 'blocked';
  reason: string;
  kind: 'uninstall' | 'remove-stale-record' | null;
  planId: string | null;
  expiresAt: string | null;
  currentVersion: string;
  target: { scope: 'user' | 'project'; path: string } | null;
}

export type ModuleAvailability = 'hidden' | 'available' | 'anonymous-denied' | 'unknown';
export interface VersionPage {
  items: { version: string; changelog: string | null; publishedAt: string | null; downloadAvailable: boolean }[];
  total: number; page: number; size: number;
}
export interface ReviewPage {
  items: { id: number; displayName: string; score: number; reviewText: string; createdAt: string }[];
  total: number; page: number; size: number;
}

declare module '@deepseek-ai/dsh-typert-protocol' {
  interface RemoteErrorDetailsMap {
    'skillhub/account-storage-error': { reason: 'SAVE_FAILED' | 'RESTORE_FAILED' | 'CLEAR_FAILED'; retryable: boolean };
    'skillhub/favorites-error': { reason: 'INVALID_INPUT' | 'UNAVAILABLE' | 'INVALID_STORE' | 'LIMIT_REACHED'; retryable: boolean };
    'skillhub/source-not-configured': { retryable: false };
    'skillhub/context-stale': { retryable: false };
    'skillhub/installation-unavailable': { retryable: boolean };
    'skillhub/target-unavailable': { retryable: boolean };
    'skillhub/invalid-installation-request': { retryable: false };
    'skillhub/request-conflict': { retryable: false };
    'skillhub/registry-error': { reason: string; retryable: boolean; status?: number; retryAfterSeconds?: number };
  }
}

/** A read-only directory probe; it does not establish download or installation availability. */
export interface RegistryConnectionTest {
  reachable: true;
  mode: 'paged' | 'limited';
  elapsedMs: number;
}

/** Path-free conversation views; references bind a trusted Host snapshot, not user authority. */
export interface ConversationInstalledResult extends InstalledSkillList {
  schemaVersion: 1; kind: 'skillhub-installed'; toolCallId: string; sourceRevision: string; sourceLabel: string;
}
export interface ConversationUpdateResult {
  schemaVersion: 1; kind: 'skillhub-update-check'; toolCallId: string; sourceRevision: string; sourceLabel: string;
  item: InstalledSkillList['items'][number]; check: InstalledUpdateCheck;
}
export interface ConversationManagementResult {
  schemaVersion: 1; kind: 'skillhub-management'; toolCallId: string;
  action: 'upgrade' | 'uninstall' | 'enable' | 'disable'; sourceRevision: string; sourceLabel: string;
  item: InstalledSkillList['items'][number];
  status: 'awaiting-confirmation' | 'cancelled' | 'blocked' | 'accepted';
  candidateVersion: string | null; reason: string;
  confirmationRef: string | null; operation: NativeOperation | null;
}

/** Path-free, read-only observations at checkedAt; never execution authorization. */
export interface SkillAvailability {
  installationState?: 'enabled' | 'disabled';
  installation?: { namespace: string; slug: string; version: string; scope: 'user' | 'project' };
  scope?: 'user' | 'project';
  checkedAt: string;
  name?: string;
  association: 'managed-reference' | 'not-associated';
  integrity: 'verified' | 'changed' | 'missing' | 'unknown';
  discovery: 'winner' | 'shadowed' | 'not-discovered' | 'unknown';
  invocation?: { userInvocable: boolean; modelInvocable: boolean };
  reason: 'installation-disabled' | 'observed' | 'host-unavailable' | 'files-missing' | 'files-unreadable' | 'local-changes'
    | 'baseline-unverified' | 'definition-unverified' | 'snapshot-unavailable' | 'snapshot-incomplete'
    | 'observation-changed' | 'not-discovered' | 'same-name-winner' | 'definition-changed' | 'read-failed';
}

export interface TogglePlanView {
  hostInstanceId: string;
  status: 'ready' | 'unchanged' | 'blocked';
  reason: string;
  planId: string | null;
  expiresAt: string | null;
  currentVersion: string;
  beforeState: 'enabled' | 'disabled';
  afterState: 'enabled' | 'disabled';
  target: { scope: 'user' | 'project'; path: string } | null;
}

/** Public views contain only logical release paths and opaque Host references. */
export interface ChangesView {
  status: 'ready' | 'blocked'; reason: string; snapshotId: string | null; expiresAt: string | null;
  kind: 'local' | 'version'; version: string; candidateVersion: string | null;
  changes: { path: string; kind: 'added' | 'modified' | 'deleted' }[];
  backupSaved?: boolean;
  /** Read-only Host path for locating a verified backup; never a mutation input. */
  backupLocation?: string;
  changelog?: string;
}
export interface ChangeDiffView { path: string; state: 'text' | 'binary' | 'too-large' | 'unavailable'; lines: {kind: 'context' | 'added' | 'deleted'; text: string}[]; truncated: boolean }
export interface FileResetPlanView { planId: string; expiresAt: string; hostInstanceId: string; paths: {path: string; kind: 'added' | 'modified' | 'deleted'}[] }

export interface PackageImportPreview { previewId: string; name: string; summary?: string; files: number; bytes: number; expiresAt: string }
export interface PackageExport { filename: string; base64: string }

export type { AccountIdentity, AccountMember, AccountNamespace, AccountPage, EditableRole, MemberCandidate,
  MemberMutation, OwnedSkill, TeamRole, UploadReceipt, UploadTarget, Visibility, WorkspaceSkills } from './account-types.js';
