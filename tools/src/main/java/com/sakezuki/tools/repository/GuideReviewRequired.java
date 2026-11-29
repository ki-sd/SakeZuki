package com.sakezuki.tools.repository;

import com.sakezuki.catalog.CatalogName;

import java.sql.SQLException;
import java.util.List;

public final class GuideReviewRequired extends SQLException {
    public record Finding(String sourceSystem, String externalKey, String entity, Long breweryNo, Long brandNo,
                          String nameJa, List<Long> candidateNos, String reason, String policy, String result) {}

    private final Finding finding;

    GuideReviewRequired(String externalKey, String entity, Long breweryNo, Long brandNo, String nameJa,
                        List<Long> candidates, String reason) {
        super("SAKE_GUIDE review required: " + entity + " / " + reason);
        finding = new Finding("SAKE_GUIDE", externalKey, entity, breweryNo, brandNo, nameJa,
                List.copyOf(candidates), reason, CatalogName.VERSION, "REVIEW_REQUIRED");
    }

    public Finding finding() {
        return finding;
    }
}
