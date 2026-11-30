-- Adding one ENUM member preserves the existing on-disk indexes and representation.
ALTER TABLE IMAGE_ASSET
    MODIFY COLUMN original_mime ENUM('image/jpeg','image/png','image/webp') NOT NULL,
    ALGORITHM=INSTANT;
