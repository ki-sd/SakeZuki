-- Apply only after reviewing V16 and substituting the production schema. Bind a distinct TLS-required account.
CREATE ROLE IF NOT EXISTS 'catalog_image_planner';
GRANT 'catalog_reader' TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.flyway_schema_history TO 'catalog_image_planner';
GRANT SELECT (no,status) ON `__CATALOG_SCHEMA__`.MEMBER TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.SAKE_IMAGE TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.IMAGE_OBJECT TO 'catalog_image_planner';
GRANT SELECT (id,source_type,transformed_mime,transformed_bytes,transformed_sha256,transform_version)
    ON `__CATALOG_SCHEMA__`.IMAGE_ASSET TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.IMAGE_RIGHTS_EVENT TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.PUBLIC_SAKE_IMAGE TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.CATALOG_IMAGE_RUN TO 'catalog_image_planner';
GRANT SELECT ON `__CATALOG_SCHEMA__`.CATALOG_IMAGE_JOB TO 'catalog_image_planner';
