package com.sakezuki.tools.migration;

import com.sakezuki.tools.images.GuideImageUrls;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;

record CatalogExecutionPlan(CatalogImagePlan.Envelope envelope, List<Long> scope) {
    static final int MAX_JOBS = 4037;

    CatalogExecutionPlan {
        scope = scope.stream().sorted().toList();
        if (scope.isEmpty() || scope.size() > MAX_JOBS || scope.getFirst() <= 0
                || scope.stream().distinct().count() != scope.size())
            throw new IllegalArgumentException("invalid_scope");
    }

    List<Target> verify() throws IOException {
        if (!CatalogImagePlan.intact(envelope)) throw new IllegalArgumentException("plan_integrity_check_failed");
        var plan = envelope.plan();
        if (plan.runId() == null || plan.items().size() > 100_000)
            throw new IllegalArgumentException("invalid_personal_plan");
        // Personal execution uses the original inventory-only format. Detached rights claims are a separate workflow.
        var rebuilt = CatalogImagePlan.create(plan.items().stream().map(CatalogImagePlan.Item::catalog).toList(),
                null, new CatalogImagePlan.Reviews(List.of(), List.of()), plan.runId(), Instant.parse(plan.createdAt()));
        if (!rebuilt.equals(envelope)) throw new IllegalArgumentException("inconsistent_personal_plan");
        var byNo = new HashMap<Long, CatalogImagePlan.Item>();
        plan.items().forEach(item -> byNo.put(item.catalog().no(), item));
        return scope.stream().map(no -> {
            var item = byNo.get(no);
            if (item == null || item.disposition() != CatalogImagePlan.Disposition.MAPPING_REVIEW_REQUIRED)
                throw new IllegalArgumentException("scope_contains_ineligible_item");
            return target(item.catalog(), item.catalogRowSha256());
        }).toList();
    }

    static Target target(CatalogImageInventory.Row row, String fingerprint) {
        if (row == null || row.managedLinks() != 0 || row.sourceId() == null || row.sourceRow() == null
                || !"SAKE_GUIDE".equals(row.sourceSystem()) || "REJECTED".equals(row.sourceReviewStatus())
                || row.legacyUrl() == null)
            throw new IllegalArgumentException("catalog_item_ineligible");
        var legacy = URI.create(row.legacyUrl());
        return new Target(row.no(), row.sourceId(), fingerprint, legacy,
                GuideImageUrls.candidates(legacy, row.sourceId()));
    }

    String scopeSha() throws IOException {
        return CatalogImagePlan.digest(scope);
    }

    record Target(long no, long sourceId, String catalogSha, URI legacy, GuideImageUrls.Candidates urls) {}
}
