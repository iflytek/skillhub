package com.iflytek.skillhub.domain.eval;

import com.iflytek.skillhub.domain.shared.exception.DomainBadRequestException;
import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EvalDatasetTest {

    private static final Instant T0 = Instant.parse("2026-12-27T09:00:00Z");
    private static final Instant T1 = Instant.parse("2026-12-27T09:02:00Z");
    private static final Instant T2 = Instant.parse("2026-12-27T09:05:00Z");

    @Test
    void datasetSourceMapsBetweenPersistedEnumAndUiDisplayType() {
        assertThat(DatasetSource.USER_PROVIDED.displayType()).isEqualTo("custom");
        assertThat(DatasetSource.MODEL_GENERATED.displayType()).isEqualTo("auto");

        assertThat(DatasetSource.fromDisplayType("custom")).isEqualTo(DatasetSource.USER_PROVIDED);
        assertThat(DatasetSource.fromDisplayType("AUTO")).isEqualTo(DatasetSource.MODEL_GENERATED);
        assertThat(DatasetSource.fromDisplayType("USER_PROVIDED")).isEqualTo(DatasetSource.USER_PROVIDED);
        assertThat(DatasetSource.fromDisplayType("MODEL_GENERATED")).isEqualTo(DatasetSource.MODEL_GENERATED);

        assertThatThrownBy(() -> DatasetSource.fromDisplayType("unknown"))
                .isInstanceOf(DomainBadRequestException.class);
        assertThatThrownBy(() -> DatasetSource.fromDisplayType(" "))
                .isInstanceOf(DomainBadRequestException.class);
    }

    @Test
    void datasetRequiresValidationBeforeFreezingAndBecomesImmutableOnceFrozen() {
        EvalDataset dataset = EvalDataset.createDraft(
                1L, 10L, "auto-suite-v1", DatasetSource.MODEL_GENERATED, "v1", "user-1", T0);

        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.DRAFT);
        assertThat(dataset.displayType()).isEqualTo("auto");
        assertThat(dataset.isFrozen()).isFalse();

        assertThatThrownBy(() -> dataset.freeze("eval/datasets/1/snapshot.json", T1))
                .isInstanceOf(DomainConflictException.class);

        assertThatThrownBy(() -> dataset.markValidated(0, T1))
                .isInstanceOf(IllegalArgumentException.class);

        dataset.markValidated(12, T1);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.VALIDATED);
        assertThat(dataset.getCaseCount()).isEqualTo(12);
        assertThat(dataset.getUpdatedAt()).isEqualTo(T1);

        dataset.freeze("eval/datasets/1/snapshot.json", T2);
        assertThat(dataset.getStatus()).isEqualTo(DatasetStatus.FROZEN);
        assertThat(dataset.isFrozen()).isTrue();
        assertThat(dataset.getSnapshotUri()).isEqualTo("eval/datasets/1/snapshot.json");
        assertThat(dataset.getFrozenAt()).isEqualTo(T2);

        assertThatThrownBy(() -> dataset.markValidated(15, T2))
                .isInstanceOf(DomainConflictException.class);
        assertThatThrownBy(() -> dataset.freeze("eval/datasets/1/other.json", T2))
                .isInstanceOf(DomainConflictException.class);
    }
}
