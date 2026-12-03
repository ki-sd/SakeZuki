package com.sakezuki.backend.auth;

import com.sakezuki.backend.image.ImageStores;
import com.sakezuki.imagecore.ImageStorage;
import com.sakezuki.imagecore.ImageFailure;
import com.sakezuki.imagecore.ImageTransform;
import com.sakezuki.imagecore.VerifiedImageStorage;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

final class CatalogImageListFixture {
    private static final Map<UUID, Integer> DELAYS = new ConcurrentHashMap<>();

    static void seed(JdbcTemplate db, ImageStores stores, long owner) throws IOException, ImageFailure {
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(1, 1, 0xffcc8844);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var media = ImageTransform.convert("image/png", bytes.toByteArray(), Set.of());
        var run = UUID.randomUUID().toString();
        db.update("""
                INSERT INTO CATALOG_IMAGE_RUN(id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback)
                VALUES(?,?,?,?,'DEVELOPMENT',60,FALSE)
                """, run, ImageTransform.sha256(run.getBytes(StandardCharsets.UTF_8)), "b".repeat(64), owner);
        attach(db, stores, run, media, 4, false, 0);
        add(db, stores, run, media, "Single", 1, 100, 1);
        add(db, stores, run, media, "Four", 4, 100, 4);
        add(db, stores, run, media, "Page", 12, 250, 12);
        add(db, stores, run, media, "Twenty", 20, 500, 20);
        add(db, stores, run, media, "Public", 12, 250, 0);
        add(db, stores, run, media, "Mixed", 20, 100, 10);
    }

    private static void add(JdbcTemplate db, ImageStores stores, String run, ImageTransform.Output result,
                            String group, int count, int delay, int privateCount) throws IOException, ImageFailure {
        for (int i = 0; i < count; i++) {
            String name = "R14CatalogFixture" + group + String.format("%02d", i);
            db.update("""
                    INSERT INTO SAKE(name_ja,brewery_no)
                    SELECT ?, no FROM BREWERY ORDER BY no LIMIT 1
                    """, name);
            long sake = db.queryForObject("SELECT no FROM SAKE WHERE name_ja=?", Long.class, name);
            attach(db, stores, run, result, sake, i < privateCount, delay);
        }
    }

    private static void attach(JdbcTemplate db, ImageStores stores, String run, ImageTransform.Output result,
                               long sake, boolean personal, int delay) throws IOException, ImageFailure {
        var original = result.original();
        var media = result.transformed();
        var asset = UUID.randomUUID();
        var key = ImageStorage.ObjectKey.forAsset(asset, result.version(), media);
        db.update("""
                INSERT INTO IMAGE_ASSET(id,source_type,evidence_ref,original_mime,original_bytes,
                  original_width,original_height,original_sha256,transformed_mime,transformed_bytes,
                  transformed_width,transformed_height,transformed_sha256,transform_version)
                VALUES (?,?,'e2e-r14',?,?,?,?,?,?,?,?,?,?,?)
                """, asset.toString(), personal ? "SAKE_GUIDE" : "USER_SUBMISSION",
                original.mimeType(), original.byteLength(), original.width(), original.height(), original.sha256(),
                media.mimeType(), media.byteLength(), media.width(), media.height(), media.sha256(), result.version());
        var area = personal ? ImageStores.Area.PRIVATE_DELIVERY : ImageStores.Area.DELIVERY;
        VerifiedImageStorage.store(stores.storage(area).orElseThrow(), key, result);
        db.update("""
                INSERT INTO IMAGE_OBJECT(asset_id,storage_area,object_key,object_version,stored_bytes,stored_sha256,storage_state,verified_at)
                VALUES(?,'DELIVERY',?,?,?,?,'VERIFIED',UTC_TIMESTAMP(6))
                """, asset.toString(), key.value(), result.version(), media.byteLength(), media.sha256());
        long object = db.queryForObject("SELECT id FROM IMAGE_OBJECT WHERE asset_id=?", Long.class, asset.toString());
        if (personal) {
            db.update("""
                    INSERT INTO CATALOG_IMAGE_JOB(run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,
                      asset_id,delivery_id,state,completed_at)
                    VALUES(?,?,1,?,'fixture','fixture','fixture',?,?,'SUCCEEDED',UTC_TIMESTAMP(6))
                    """, run, sake, ImageTransform.sha256(Long.toString(sake).getBytes(StandardCharsets.UTF_8)), asset.toString(), object);
        } else {
            db.update("""
                    INSERT INTO IMAGE_RIGHTS_EVENT(asset_id,decision,scope,evidence_ref,decided_by,valid_from)
                    VALUES(?,'GRANTED','PUBLIC_WEB','e2e-r14','e2e',UTC_TIMESTAMP(6))
                    """, asset.toString());
            db.update("""
                    INSERT INTO SAKE_IMAGE(sake_no,asset_id,object_id,rights_event_id,is_primary)
                    SELECT ?,asset_id,?,id,TRUE FROM IMAGE_RIGHTS_EVENT WHERE asset_id=?
                    """, sake, object, asset.toString());
        }
        DELAYS.put(asset, delay);
    }

    static void delay(ImageStorage.ObjectKey key) throws IOException {
        String[] segments = key.value().split("/", 3);
        if (segments.length != 3 || !segments[0].equals("asset")) return;
        Integer delay = DELAYS.get(UUID.fromString(segments[1]));
        if (delay == null) return;
        try {
            Thread.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted test delivery", interrupted);
        }
    }

    private CatalogImageListFixture() {}
}
