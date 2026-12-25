package com.sakezuki.backend.image;

import com.sakezuki.imagecore.ImageStorage;

import java.util.Optional;

public interface ImageStores {
    enum Area { STAGING, DELIVERY, PRIVATE_DELIVERY }

    Optional<ImageStorage.Readable> storage(Area area);

    default boolean canErase(Area area) { return false; }

    default void erase(Area area, ImageStorage.ObjectKey key) throws java.io.IOException {
        throw new java.io.IOException("Object erasure is not configured");
    }
}
