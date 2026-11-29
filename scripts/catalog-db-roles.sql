-- Replace __CATALOG_SCHEMA__ with a reviewed schema identifier.
-- Bind these roles to separate, host-restricted accounts and make only the intended role default.
CREATE ROLE 'catalog_reader', 'catalog_guide_writer', 'catalog_backend_runtime', 'catalog_migrator';
-- Schema-wide grants (apply before Flyway).
-- Full application DML within its schema. Never grant these credentials to a batch.
GRANT SELECT, INSERT, UPDATE, DELETE ON `__CATALOG_SCHEMA__`.* TO 'catalog_backend_runtime';
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, ALTER, DROP, INDEX, REFERENCES,
      CREATE TEMPORARY TABLES, CREATE VIEW, SHOW VIEW
    ON `__CATALOG_SCHEMA__`.* TO 'catalog_migrator';

-- Table-specific grants (apply after Flyway).
GRANT SELECT ON `__CATALOG_SCHEMA__`.SAKE TO 'catalog_reader';
GRANT SELECT ON `__CATALOG_SCHEMA__`.BREWERY TO 'catalog_reader';
GRANT SELECT ON `__CATALOG_SCHEMA__`.BRAND TO 'catalog_reader';
GRANT SELECT ON `__CATALOG_SCHEMA__`.SAKE_SOURCE TO 'catalog_reader';
GRANT SELECT ON `__CATALOG_SCHEMA__`.BREWERY_SOURCE TO 'catalog_reader';
GRANT SELECT ON `__CATALOG_SCHEMA__`.BRAND_SOURCE TO 'catalog_reader';
GRANT 'catalog_reader' TO 'catalog_guide_writer';
GRANT SELECT ON `__CATALOG_SCHEMA__`.flyway_schema_history TO 'catalog_guide_writer';
GRANT SELECT, UPDATE (id) ON `__CATALOG_SCHEMA__`.GUIDE_CATALOG_WRITE_MUTEX TO 'catalog_guide_writer';
GRANT INSERT (source_id,brewery_no,brand_no,name_ja,name_kana,sake_type,rice,polishing_ratio,yeast,sake_meter_value,acidity,alcohol_percentage),
      UPDATE (no,brewery_no,brand_no,name_ja,name_kana,sake_type,rice,polishing_ratio,yeast,sake_meter_value,acidity,alcohol_percentage)
    ON `__CATALOG_SCHEMA__`.SAKE TO 'catalog_guide_writer';
GRANT INSERT (source_id,name_ja,name_kana,corporation_name,founded_year,prefecture,address,post,phone,website,tour_available,latitude,longitude),
      UPDATE (no,name_ja,name_kana,corporation_name,founded_year,prefecture,address,post,phone,website,tour_available,latitude,longitude)
    ON `__CATALOG_SCHEMA__`.BREWERY TO 'catalog_guide_writer';
GRANT INSERT (source_id,brewery_no,name_ja,name_kana),
      UPDATE (no,brewery_no,name_ja,name_kana)
    ON `__CATALOG_SCHEMA__`.BRAND TO 'catalog_guide_writer';
GRANT INSERT (sake_no,source_system,external_key), UPDATE (sake_no)
    ON `__CATALOG_SCHEMA__`.SAKE_SOURCE TO 'catalog_guide_writer';
GRANT INSERT (brewery_no,source_system,external_key), UPDATE (brewery_no)
    ON `__CATALOG_SCHEMA__`.BREWERY_SOURCE TO 'catalog_guide_writer';
GRANT INSERT (brand_no,source_system,external_key), UPDATE (brand_no)
    ON `__CATALOG_SCHEMA__`.BRAND_SOURCE TO 'catalog_guide_writer';
