package com.iflytek.skillhub.domain.githubsync;

import com.iflytek.skillhub.domain.security.SecurityAudit;
import com.iflytek.skillhub.domain.security.SecurityVerdict;

/**
 * Scan-round callbacks for the GitHub-sync auto-publication engine.
 *
 * <p>The domain scan service stays independent of the binding/infra layer. The application-side
 * {@code GithubSyncAutoPublicationService} implements this hook; the methods mirror the team-only
 * automatic publication contract so the same serialization discipline applies. Absent a binding
 * (no hook wired), GitHub-sync submissions simply stay in the normal review queue.
 */
public interface GithubSyncScanCompletionHook {

    /** Serializes scan completion with grant changes; no-op for versions without eligible work. */
    default void lockForScanCompletion(Long versionId, SecurityAudit audit) {
    }

    /** Called once by the callback that completed the version's current scan round. */
    default void onCurrentScanCompleted(Long versionId, String scanTaskId, SecurityVerdict verdict) {
    }

    /** Called once when the current scan round failed, timed out or was never dispatchable. */
    default void onCurrentScanFailed(Long versionId, String scanTaskId) {
    }
}
