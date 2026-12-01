-- Install before use on a V16+ schema, substituting the reviewed schema name.
-- Require distinct accounts with exactly one default role. Backend uses its existing role.
CREATE ROLE IF NOT EXISTS 'catalog_image_approver', 'catalog_image_migrator';

GRANT SELECT, INSERT (id,plan_sha,scope_sha,owner_no,execution_mode,max_jobs,allow_fallback),
      UPDATE (state,generation,blocked_count,not_before)
    ON `__CATALOG_SCHEMA__`.CATALOG_IMAGE_RUN TO 'catalog_image_approver';

GRANT 'catalog_reader' TO 'catalog_image_migrator';
GRANT SELECT, UPDATE (id) ON `__CATALOG_SCHEMA__`.GUIDE_CATALOG_WRITE_MUTEX TO 'catalog_image_migrator';
GRANT SELECT ON `__CATALOG_SCHEMA__`.SAKE_IMAGE TO 'catalog_image_migrator';
GRANT SELECT ON `__CATALOG_SCHEMA__`.PUBLIC_SAKE_IMAGE TO 'catalog_image_migrator';
GRANT SELECT ON `__CATALOG_SCHEMA__`.IMAGE_RIGHTS_EVENT TO 'catalog_image_migrator';
GRANT SELECT (id,source_type,transformed_mime,transformed_bytes,transformed_sha256,transform_version)
    ON `__CATALOG_SCHEMA__`.IMAGE_ASSET TO 'catalog_image_migrator';
GRANT SELECT ON `__CATALOG_SCHEMA__`.IMAGE_OBJECT TO 'catalog_image_migrator';
GRANT SELECT, INSERT (id,source_type,evidence_ref,original_mime,original_bytes,original_width,original_height,
      original_sha256,transformed_mime,transformed_bytes,transformed_width,transformed_height,transformed_sha256,transform_version)
    ON `__CATALOG_SCHEMA__`.CATALOG_MIGRATION_ASSET TO 'catalog_image_migrator';
GRANT SELECT, INSERT (asset_id,storage_area,object_key,object_version),
      UPDATE (storage_state,stored_bytes,stored_sha256,verified_at,attempt,failure_code)
    ON `__CATALOG_SCHEMA__`.CATALOG_MIGRATION_OBJECT TO 'catalog_image_migrator';
GRANT SELECT, UPDATE (blocked_count,not_before)
    ON `__CATALOG_SCHEMA__`.CATALOG_IMAGE_RUN TO 'catalog_image_migrator';
GRANT SELECT, INSERT (run_id,sake_no,source_id,catalog_sha,legacy_url,preferred_url,fallback_url,asset_id),
      UPDATE (requested_url,final_url,delivery_id,state,attempts,lease_owner,lease_until,generation,run_generation,
              retry_at,failure_code,completed_at)
    ON `__CATALOG_SCHEMA__`.CATALOG_IMAGE_JOB TO 'catalog_image_migrator';
