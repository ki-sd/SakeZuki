package com.sakezuki.tools.migration;

import com.sakezuki.tools.images.ImageApproval;
import com.sakezuki.tools.mapping.ProductMapping;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.sakezuki.tools.migration.CatalogImagePlan.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogImagePlanTest {
    private static final Instant NOW = Instant.parse("2026-11-30T00:00:00Z");
    private static final UUID RUN = new UUID(0, 1);
    private static final String DETAIL = "https://sake-guide.com/sake/example-42";
    private static final Media MEDIA = new Media("https://example.invalid/image.png", null);
    private static final ProductMapping.Facts FACTS = new ProductMapping.Facts(
            "酒", "蔵", "銘柄", "純米酒", "60%", "sparkling");
    private static final CatalogImageInventory.Row BASE = row(1, 42, "酒", true, 0, null);

    @Test
    void separatesUnconfirmedMappingAndRightsFromReviewedCandidate() throws Exception {
        var match = match(BASE, FACTS, DETAIL);
        assertEquals(Disposition.MAPPING_REVIEW_REQUIRED, plan(BASE, match, null, null).disposition());
        var mapping = approve(BASE, "example-42", DETAIL, MEDIA);
        var missing = plan(BASE, match, mapping, null);
        assertEquals(MappingState.APPROVAL_RECORDED, missing.evidence().mapping());
        assertEquals(Disposition.RIGHTS_REVIEW_REQUIRED, missing.disposition());
        var candidate = plan(BASE, match, mapping, grant(mapping, ImageApproval.RightsStatus.AUTHORIZED, false,
                Set.of(ImageApproval.Use.values()), NOW.minusSeconds(1), NOW.plusSeconds(1)));
        assertEquals(Disposition.CANDIDATE_FOR_EXECUTION_REVIEW, candidate.disposition());
        assertTrue(candidate.requiresReview());
        assertEquals(MEDIA, candidate.media());
        assertEquals(DETAIL, candidate.evidence().approval().detailUrl());
    }

    @ParameterizedTest
    @EnumSource(value = RightsState.class, names = {"DENIED", "REVOKED", "EXPIRED", "NOT_YET_VALID", "UNCONFIRMED"})
    void refusesInactiveIncompleteOrRevokedRights(RightsState expected) throws Exception {
        var match = match(BASE, FACTS, DETAIL);
        var mapping = approve(BASE, "example-42", DETAIL, MEDIA);
        var result = plan(BASE, match, mapping, grant(mapping,
                expected == RightsState.DENIED ? ImageApproval.RightsStatus.DENIED : ImageApproval.RightsStatus.AUTHORIZED,
                expected == RightsState.REVOKED, expected == RightsState.UNCONFIRMED ? Set.of() : Set.of(ImageApproval.Use.values()),
                expected == RightsState.NOT_YET_VALID ? NOW.plusSeconds(1) : NOW.minusSeconds(1),
                expected == RightsState.EXPIRED ? NOW : NOW.plusSeconds(2)));
        assertEquals(expected, result.evidence().rights());
        assertEquals(Disposition.RIGHTS_REVIEW_REQUIRED, result.disposition());
    }

    @Test
    void refusesChangedCatalogAndManipulatedMatchingFacts() throws Exception {
        var mapping = approve(BASE, "example-42", DETAIL, MEDIA);
        var changed = row(1, 42, "別の酒", true, 0, null);
        assertEquals(MappingState.STALE_OR_CONFLICTING, plan(changed, match(BASE, FACTS, DETAIL), mapping, null).evidence().mapping());
        assertEquals(MappingState.STALE_OR_CONFLICTING, plan(changed, match(BASE, FACTS, DETAIL),
                approve(changed, "example-42", DETAIL, MEDIA), null).evidence().mapping());
        var wrongId = match(BASE, FACTS, "https://sake-guide.com/sake/example-43");
        assertEquals(MappingState.STALE_OR_CONFLICTING, plan(BASE, wrongId, mapping, null).evidence().mapping());
    }

    @Test
    void localInputCanBeReviewedWithoutReadingAnyFileAndRightsMustBindIt() throws Exception {
        var none = row(1, 42, "酒", false, 0, null);
        assertEquals(Disposition.NO_IMAGE, plan(none, null, null, null).disposition());
        var local = new Media(null, "a".repeat(64));
        var approved = approve(none, "example-42", DETAIL, local);
        var remote = approve(none, "example-42", DETAIL, MEDIA);
        var rights = grant(remote, ImageApproval.RightsStatus.AUTHORIZED, false,
                Set.of(ImageApproval.Use.values()), NOW.minusSeconds(1), NOW.plusSeconds(1));
        assertEquals(Disposition.RIGHTS_REVIEW_REQUIRED, plan(none, match(none, FACTS, DETAIL), approved, rights).disposition());
        assertEquals(Disposition.CANDIDATE_FOR_EXECUTION_REVIEW, plan(none, match(none, FACTS, DETAIL), approved,
                grant(approved, ImageApproval.RightsStatus.AUTHORIZED, false, Set.of(ImageApproval.Use.values()),
                        NOW.minusSeconds(1), NOW.plusSeconds(1))).disposition());
        assertFalse(new Media("https://example.invalid/image.png?signature=fixture", null).valid());
        assertFalse(new Media("https://user@example.invalid/image.png", null).valid());
        assertFalse(new Media("http://example.invalid/image.png", null).valid());
        assertNull(CatalogImageInventory.readableUrl("https://example.invalid/image.png#fragment"));
    }

    @Test
    void protectsUgcActiveRepresentativeAndWithdrawnHistoryBeforeSelecting() throws Exception {
        assertEquals(Disposition.PROTECT_UGC_IMAGE,
                plan(row(1, 42, "酒", true, 1, "USER_SUBMISSION"), null, null, null).disposition());
        assertEquals(Disposition.PROTECT_MANAGED_IMAGE,
                plan(row(1, 42, "酒", true, 1, "ADMIN"), null, null, null).disposition());
        assertEquals(Disposition.PROTECT_MANAGED_HISTORY,
                plan(row(1, 42, "酒", true, 1, null), null, null, null).disposition());
    }

    @Test
    void rejectsDuplicateRowsAndCrossProductApprovalClaims() throws Exception {
        var other = row(2, 43, "酒", true, 0, null);
        var approval = approve(BASE, "example-42", DETAIL, MEDIA);
        var duplicatePath = approve(other, "example-42", DETAIL, MEDIA);
        assertThrows(IllegalArgumentException.class, () -> create(List.of(BASE, BASE), null,
                new Reviews(List.of(), List.of()), RUN, NOW));
        assertThrows(IllegalArgumentException.class, () -> create(List.of(BASE, other), null,
                new Reviews(List.of(approval, duplicatePath), List.of()), RUN, NOW));
        assertThrows(IllegalArgumentException.class, () -> create(List.of(BASE), null,
                new Reviews(List.of(approval, approval), List.of()), RUN, NOW));
    }

    @Test
    void hashesCanonicalPlanAndDetectsTampering() throws Exception {
        var empty = new Reviews(List.of(), List.of());
        var second = row(2, 43, "酒", false, 0, null);
        var a = create(List.of(BASE, second), null, empty, RUN, NOW);
        var b = create(List.of(second, BASE), null, empty, RUN, NOW);
        assertEquals(a, b);
        var raw = JSON.writeValueAsString(a);
        assertTrue(intact(JSON.readValue(raw, Envelope.class)));
        assertFalse(intact(JSON.readValue(raw.replace("\"disposition\":\"MAPPING_REVIEW_REQUIRED\"", "\"disposition\":\"NO_IMAGE\""), Envelope.class)));
        assertThrows(java.io.IOException.class, () -> JSON.readValue(raw.replace("\"dryRun\":true",
                "\"dryRun\":true,\"dryRun\":false"), Envelope.class));
        assertEquals(2, a.plan().summary().total());
        assertEquals(1, a.plan().summary().withLegacyUrl());
        assertEquals(1, a.plan().summary().withoutLegacyUrl());
    }

    private static Item plan(CatalogImageInventory.Row row, ProductMapping.Report mapping, MappingReview review,
                             RightsReview rights) throws Exception {
        return create(List.of(row), mapping, new Reviews(review == null ? List.of() : List.of(review),
                rights == null ? List.of() : List.of(rights)), RUN, NOW).plan().items().getFirst();
    }

    private static ProductMapping.Report match(CatalogImageInventory.Row row, ProductMapping.Facts facts, String detail) {
        return ProductMapping.review(List.of(new ProductMapping.Legacy(row.no(), row.sourceId(), facts)),
                List.of(new ProductMapping.Candidate(detail, null, facts, "candidate-fixture")));
    }

    private static MappingReview approve(CatalogImageInventory.Row row, String path, String detail, Media media) throws Exception {
        return new MappingReview(row.no(), row.sourceId(), digest(row), true, path, detail, "candidate-fixture",
                "mapping-" + row.no(), "reviewer-fixture", NOW.minusSeconds(10).toString(), media);
    }

    private static RightsReview grant(MappingReview review, ImageApproval.RightsStatus status, boolean revoked,
                                     Set<ImageApproval.Use> uses, Instant from, Instant until) {
        return new RightsReview(review.no(), review.sourceId(), review.approvalRef(), review.media(), status, revoked,
                "rights-fixture", uses, from.toString(), until.toString());
    }

    private static CatalogImageInventory.Row row(long no, long id, String name, boolean hasUrl, long history, String source) {
        return new CatalogImageInventory.Row(no, id, "SAKE_GUIDE", no, "VERIFIED", name, 1, "蔵", 2L, "銘柄",
                "純米酒", "60%", null, null, "2026-11-30 00:00:00", hasUrl,
                hasUrl ? "https://example.invalid/legacy.png" : null, null, history, history,
                source == null ? null : no, null, source, null, null, CatalogImageInventory.CurrentRights.NONE,
                CatalogImageInventory.ManagedObject.NONE, false);
    }
}
