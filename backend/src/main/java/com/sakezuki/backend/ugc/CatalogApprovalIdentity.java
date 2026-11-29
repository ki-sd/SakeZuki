package com.sakezuki.backend.ugc;

import com.sakezuki.catalog.CatalogName;

final class CatalogApprovalIdentity {
    private CatalogApprovalIdentity() {}

    static String name(String value) {
        return CatalogName.normalize(value);
    }

    static byte[] key(String normalized) {
        return CatalogName.key(normalized);
    }
}
