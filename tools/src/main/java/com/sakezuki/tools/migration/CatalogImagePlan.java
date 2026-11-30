package com.sakezuki.tools.migration;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.tools.images.ImageApproval;
import com.sakezuki.tools.mapping.ProductLinks;
import com.sakezuki.tools.mapping.ProductMapping;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

final class CatalogImagePlan {
    enum MappingState { UNCONFIRMED, REJECTED, STALE_OR_CONFLICTING, APPROVAL_RECORDED }
    enum RightsState { UNCONFIRMED, DENIED, REVOKED, NOT_YET_VALID, EXPIRED, GRANT_RECORDED }
    enum Disposition {
        PROTECT_UGC_IMAGE, PROTECT_MANAGED_IMAGE, PROTECT_MANAGED_HISTORY, OUTSIDE_GUIDE_CATALOG,
        NO_IMAGE, MAPPING_REVIEW_REQUIRED, RIGHTS_REVIEW_REQUIRED, CANDIDATE_FOR_EXECUTION_REVIEW
    }

    // Exactly one source: an unsigned HTTPS URL or a SHA-256 of a reviewed local input.
    record Media(String httpsUrl, String localSha256) {
        boolean valid() {
            if (httpsUrl == null) return sha256(localSha256);
            if (localSha256 != null || httpsUrl.length() > 2048
                    || !httpsUrl.equals(CatalogImageInventory.readableUrl(httpsUrl))) return false;
            URI uri = URI.create(httpsUrl);
            return "https".equalsIgnoreCase(uri.getScheme()) && (uri.getPort() == -1 || uri.getPort() == 443);
        }
    }
    record MappingReview(long no, long sourceId, String catalogRowSha256, boolean approved, String pathKey,
                         String detailUrl, String candidateEvidenceRef, String approvalRef, String reviewedBy,
                         String reviewedAt, Media media) {}
    record RightsReview(long no, long sourceId, String mappingApprovalRef, Media media,
                        ImageApproval.RightsStatus status, Boolean revoked, String evidenceRef,
                        Set<ImageApproval.Use> uses, String validFrom, String validUntil) {}
    record Reviews(List<MappingReview> mappings, List<RightsReview> rights) {}
    record ApprovalLocation(String sourceSystem, String pathKey, String detailUrl, String candidateEvidenceRef,
                            String reviewedBy, String reviewedAt) {}
    record ReviewEvidence(ProductMapping.Status mappingStatus, MappingState mapping, String mappingApprovalRef,
                          ApprovalLocation approval,
                          RightsState rights, String rightsEvidenceRef, String validFrom, String validUntil) {}
    record Item(CatalogImageInventory.Row catalog, String catalogRowSha256, ReviewEvidence evidence, Media media,
                Disposition disposition, boolean requiresReview) {}
    record Summary(long total, long withLegacyUrl, long withoutLegacyUrl, long managed,
                   long publicMetadataEligible, long ugcPrimary, Map<Disposition, Long> dispositions,
                   Map<MappingState, Long> mappings, Map<RightsState, Long> rights,
                   Map<CatalogImageInventory.ManagedObject, Long> managedObjects,
                   Map<CatalogImageInventory.CurrentRights, Long> managedRights) {}
    record Plan(int schemaVersion, boolean dryRun, UUID runId, String createdAt, String catalogSha256,
                Summary summary, List<Item> items) {}
    record Envelope(Plan plan, String sha256) {}

    static final ObjectMapper JSON = JsonMapper.builder()
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .build();

    static Envelope create(List<CatalogImageInventory.Row> catalog, ProductMapping.Report mapping, Reviews reviews,
                           UUID runId, Instant now) throws IOException {
        List<CatalogImageInventory.Row> sorted = catalog.stream()
                .sorted(java.util.Comparator.comparingLong(CatalogImageInventory.Row::no)).toList();
        unique(sorted, CatalogImageInventory.Row::no);
        if (mapping != null && (mapping.schemaVersion() != 1 || !mapping.dryRun() || mapping.rows() == null))
            throw new IllegalArgumentException("unsupported_mapping_report");
        var matches = mapping == null ? Map.<Long, ProductMapping.Row>of() : unique(mapping.rows(), ProductMapping.Row::no);
        var approvals = unique(reviews.mappings(), MappingReview::no);
        var grants = unique(reviews.rights(), RightsReview::no);
        var distinctPaths = new HashSet<String>();
        var distinctApprovals = new HashSet<String>();
        for (MappingReview review : approvals.values()) {
            // The path key and approval reference are one-to-one across approved Guide rows.
            if (review.approved() && (!distinctPaths.add(review.pathKey()) || !distinctApprovals.add(review.approvalRef())))
                throw new IllegalArgumentException("conflicting_approved_mapping");
        }
        var catalogNos = new HashSet<>(sorted.stream().map(CatalogImageInventory.Row::no).toList());
        if (!catalogNos.containsAll(approvals.keySet()) || !catalogNos.containsAll(grants.keySet()))
            throw new IllegalArgumentException("review_outside_catalog");
        var items = new java.util.ArrayList<Item>(sorted.size());
        for (var row : sorted) {
            long no = row.no();
            items.add(item(row, matches.get(no), approvals.get(no), grants.get(no), now));
        }
        var plan = new Plan(1, true, runId, now.toString(), digest(sorted), summarize(items), List.copyOf(items));
        return new Envelope(plan, digest(plan));
    }

    private static Item item(CatalogImageInventory.Row row, ProductMapping.Row match, MappingReview review,
                             RightsReview grant, Instant now) throws IOException {
        String rowHash = digest(row);
        MappingState mapping = mappingState(row, rowHash, match, review, now);
        boolean recorded = mapping == MappingState.APPROVAL_RECORDED;
        RightsState rights = recorded ? rightsState(review, grant, now) : RightsState.UNCONFIRMED;
        var approval = recorded ? new ApprovalLocation("SAKE_GUIDE", review.pathKey(), review.detailUrl(),
                review.candidateEvidenceRef(), review.reviewedBy(), timeOrNull(review.reviewedAt())) : null;
        var evidence = new ReviewEvidence(match == null ? null : match.status(), mapping,
                review == null ? null : safeRef(review.approvalRef()), approval, rights,
                grant == null ? null : safeRef(grant.evidenceRef()),
                grant == null ? null : timeOrNull(grant.validFrom()), grant == null ? null : timeOrNull(grant.validUntil()));
        boolean hasApprovedInput = recorded && review.media() != null;
        Disposition disposition;
        if ("USER_SUBMISSION".equals(row.primarySource())) disposition = Disposition.PROTECT_UGC_IMAGE;
        else if (row.primaryLink() != null) disposition = Disposition.PROTECT_MANAGED_IMAGE;
        else if (row.managedLinks() > 0) disposition = Disposition.PROTECT_MANAGED_HISTORY;
        else if (row.sourceId() == null || row.sourceRow() == null || "REJECTED".equals(row.sourceReviewStatus()))
            disposition = Disposition.OUTSIDE_GUIDE_CATALOG;
        else if (!row.hasLegacyUrl() && !hasApprovedInput) disposition = Disposition.NO_IMAGE;
        else if (!recorded) disposition = Disposition.MAPPING_REVIEW_REQUIRED;
        else if (rights != RightsState.GRANT_RECORDED) disposition = Disposition.RIGHTS_REVIEW_REQUIRED;
        else disposition = Disposition.CANDIDATE_FOR_EXECUTION_REVIEW;
        boolean requiresReview = switch (disposition) {
            case MAPPING_REVIEW_REQUIRED, RIGHTS_REVIEW_REQUIRED, CANDIDATE_FOR_EXECUTION_REVIEW -> true;
            default -> false;
        };
        return new Item(row, rowHash, evidence, hasApprovedInput ? review.media() : null, disposition, requiresReview);
    }

    private static MappingState mappingState(CatalogImageInventory.Row row, String rowHash, ProductMapping.Row match,
                                             MappingReview review, Instant now) {
        if (review == null) return MappingState.UNCONFIRMED;
        if (!review.approved()) return MappingState.REJECTED;
        Instant reviewedAt = instant(review.reviewedAt());
        if (row.sourceId() == null || row.sourceId() != review.sourceId() || row.sourceRow() == null
                || "REJECTED".equals(row.sourceReviewStatus()) || !rowHash.equals(review.catalogRowSha256())
                || match == null || match.sourceId() == null || match.sourceId() != review.sourceId()
                || match.status() != ProductMapping.Status.ONE_TO_ONE_REVIEW || match.candidates() == null
                || match.candidates().size() != 1 || review.media() == null || !review.media().valid()
                || safeRef(review.approvalRef()) == null || safeRef(review.candidateEvidenceRef()) == null
                || safeRef(review.reviewedBy()) == null || reviewedAt == null || reviewedAt.isAfter(now))
            return MappingState.STALE_OR_CONFLICTING;
        var candidate = match.candidates().getFirst();
        // Supplement missing legacy variant data with the reviewed evidence, but require all known DB facts.
        var catalogFacts = new ProductMapping.Facts(row.name(), row.brewery(), row.brand(), row.designation(),
                row.polishingRatio(), row.variant());
        if (!ProductMapping.matchesKnownFacts(catalogFacts, match.legacyFacts())
                || candidate == null || !ProductMapping.matchesKnownFacts(catalogFacts, candidate.facts()))
            return MappingState.STALE_OR_CONFLICTING;
        try {
            var expected = ProductLinks.detail(review.detailUrl(), null);
            if (expected.equals(candidate.link()) && expected.url().equals(review.detailUrl())
                    && expected.numericId() == review.sourceId() && expected.pathKey().equals(review.pathKey())
                    && review.candidateEvidenceRef().equals(candidate.evidenceRef())
                    && List.of().equals(candidate.differences()) && List.of().equals(candidate.missingFields()))
                return MappingState.APPROVAL_RECORDED;
        } catch (IllegalArgumentException ignored) {
            // Invalid approval URLs are review failures, never emitted as executable media.
        }
        return MappingState.STALE_OR_CONFLICTING;
    }

    private static RightsState rightsState(MappingReview review, RightsReview grant, Instant now) {
        if (grant == null || review.sourceId() != grant.sourceId()
                || !review.approvalRef().equals(grant.mappingApprovalRef()) || !review.media().equals(grant.media())
                || safeRef(grant.evidenceRef()) == null) return RightsState.UNCONFIRMED;
        if (Boolean.TRUE.equals(grant.revoked())) return RightsState.REVOKED;
        if (grant.status() == ImageApproval.RightsStatus.DENIED) return RightsState.DENIED;
        Instant from = instant(grant.validFrom());
        Instant until = instant(grant.validUntil());
        if (grant.status() != ImageApproval.RightsStatus.AUTHORIZED || grant.revoked() == null || grant.uses() == null
                || !grant.uses().containsAll(Set.of(ImageApproval.Use.values()))
                || from == null || until == null || !from.isBefore(until)) return RightsState.UNCONFIRMED;
        if (now.isBefore(from)) return RightsState.NOT_YET_VALID;
        if (!now.isBefore(until)) return RightsState.EXPIRED;
        return RightsState.GRANT_RECORDED;
    }

    private static Summary summarize(List<Item> items) {
        long legacy = 0, managed = 0, eligible = 0, ugc = 0;
        var dispositions = new EnumMap<Disposition, Long>(Disposition.class);
        var mappings = new EnumMap<MappingState, Long>(MappingState.class);
        var rights = new EnumMap<RightsState, Long>(RightsState.class);
        var objects = new EnumMap<CatalogImageInventory.ManagedObject, Long>(CatalogImageInventory.ManagedObject.class);
        var managedRights = new EnumMap<CatalogImageInventory.CurrentRights, Long>(CatalogImageInventory.CurrentRights.class);
        for (var item : items) {
            var row = item.catalog();
            if (row.hasLegacyUrl()) legacy++;
            if (row.managedLinks() > 0) managed++;
            if (row.publicMetadataEligible()) eligible++;
            if ("USER_SUBMISSION".equals(row.primarySource())) ugc++;
            dispositions.merge(item.disposition(), 1L, Long::sum);
            mappings.merge(item.evidence().mapping(), 1L, Long::sum);
            rights.merge(item.evidence().rights(), 1L, Long::sum);
            objects.merge(row.managedObject(), 1L, Long::sum);
            managedRights.merge(row.primaryRights(), 1L, Long::sum);
        }
        return new Summary(items.size(), legacy, items.size() - legacy, managed, eligible, ugc,
                Map.copyOf(dispositions), Map.copyOf(mappings), Map.copyOf(rights), Map.copyOf(objects), Map.copyOf(managedRights));
    }

    static boolean intact(Envelope envelope) throws IOException {
        return envelope != null && envelope.plan() != null && envelope.plan().schemaVersion() == 1
                && envelope.plan().dryRun() && digest(envelope.plan()).equals(envelope.sha256());
    }

    static String digest(Object value) throws IOException {
        return ImageTransform.sha256(JSON.writeValueAsBytes(value));
    }

    static String hashText(String value) {
        return ImageTransform.sha256(value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean sha256(String value) {
        return value != null && value.matches("[a-f0-9]{64}");
    }

    private static Instant instant(String value) {
        try {
            return value == null ? null : Instant.parse(value);
        } catch (java.time.format.DateTimeParseException ignored) {
            return null;
        }
    }

    private static String timeOrNull(String value) {
        Instant time = instant(value);
        return time == null ? null : time.toString();
    }

    // Opaque approval references can be resolved in the review system; URLs and free text stay out of the report.
    private static String safeRef(String value) {
        return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}") ? value : null;
    }

    private static <T> Map<Long, T> unique(List<T> entries, Function<T, Long> key) {
        var result = new HashMap<Long, T>();
        for (T entry : entries) {
            Long no = entry == null ? null : key.apply(entry);
            if (no == null || no <= 0 || result.putIfAbsent(no, entry) != null)
                throw new IllegalArgumentException("invalid_or_duplicate_catalog_no");
        }
        return result;
    }

    private CatalogImagePlan() {}
}
