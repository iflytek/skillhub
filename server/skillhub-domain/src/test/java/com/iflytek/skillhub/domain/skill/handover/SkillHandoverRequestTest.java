package com.iflytek.skillhub.domain.skill.handover;

import com.iflytek.skillhub.domain.shared.exception.DomainConflictException;
import com.iflytek.skillhub.domain.skill.SkillOwnershipType;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class SkillHandoverRequestTest {

    private static final Instant NOW = Instant.parse("2026-12-01T00:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(60);
    private static final Instant EXPIRY = NOW.plusSeconds(14 * 24 * 3600);

    private SkillHandoverRequest pending() {
        return SkillHandoverRequest.start(
                10L, 20L, SkillHandoverKind.VOLUNTARY, SkillOwnershipType.USER,
                "owner-1", null, 3, "recipient-1", "owner-1", "please take over",
                NOW, EXPIRY);
    }

    @Test
    void startsPendingWithTheOwnershipSnapshot() {
        SkillHandoverRequest request = pending();

        assertEquals(SkillHandoverStatus.PENDING, request.getStatus());
        assertEquals(10L, request.getSkillId());
        assertEquals(20L, request.getNamespaceId());
        assertEquals(SkillOwnershipType.USER, request.getFromOwnershipType());
        assertEquals("owner-1", request.getFromOwnerId());
        assertEquals(3, request.getFromOwnershipRevision());
        assertEquals("recipient-1", request.getToUserId());
        assertTrue(request.isPending());
    }

    @Test
    void acceptsOnce() {
        SkillHandoverRequest request = pending();

        request.accept("recipient-1", LATER);

        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
        assertEquals("recipient-1", request.getDecidedBy());
        assertEquals(LATER, request.getDecidedAt());
        assertFalse(request.isPending());
    }

    @Test
    void aDecidedRequestCannotChangeAgain() {
        SkillHandoverRequest request = pending();
        request.accept("recipient-1", LATER);

        DomainConflictException error = assertThrows(DomainConflictException.class,
                () -> request.reject("recipient-1", "changed my mind", LATER));

        assertEquals("error.skill.handover.notPending", error.messageCode());
        assertEquals(SkillHandoverStatus.ACCEPTED, request.getStatus());
    }

    @Test
    void acceptingAfterExpiryMarksTheRequestExpired() {
        SkillHandoverRequest request = pending();
        Instant afterExpiry = EXPIRY.plusSeconds(1);

        DomainConflictException error = assertThrows(DomainConflictException.class,
                () -> request.accept("recipient-1", afterExpiry));

        assertEquals("error.skill.handover.expired", error.messageCode());
        assertEquals(SkillHandoverStatus.EXPIRED, request.getStatus());
    }

    @Test
    void expiryIsIdempotentAndLeavesDecidedRequestsAlone() {
        SkillHandoverRequest request = pending();
        request.expire(EXPIRY.plusSeconds(1));
        assertEquals(SkillHandoverStatus.EXPIRED, request.getStatus());
        request.expire(EXPIRY.plusSeconds(2));
        assertEquals(SkillHandoverStatus.EXPIRED, request.getStatus());

        SkillHandoverRequest accepted = pending();
        accepted.accept("recipient-1", LATER);
        accepted.expire(EXPIRY.plusSeconds(1));
        assertEquals(SkillHandoverStatus.ACCEPTED, accepted.getStatus());
    }

    @Test
    void invalidateRecordsTheReasonAndCannotOverrideADecision() {
        SkillHandoverRequest request = pending();
        request.invalidate("owner returned", LATER);
        assertEquals(SkillHandoverStatus.INVALIDATED, request.getStatus());
        assertEquals("owner returned", request.getDecisionNote());

        SkillHandoverRequest rejected = pending();
        rejected.reject("recipient-1", "no", LATER);
        rejected.invalidate("late", LATER);
        assertEquals(SkillHandoverStatus.REJECTED, rejected.getStatus());
    }
}
