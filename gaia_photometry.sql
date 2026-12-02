USE astro_gaia;

CREATE TABLE gaia_photometry (
    source_id BIGINT NOT NULL PRIMARY KEY,
    phot_bp_mean_mag FLOAT NULL,
    phot_rp_mean_mag FLOAT NULL,
    azero_gspphot FLOAT NULL,
    ag_gspphot FLOAT NULL,
    abp_gspphot FLOAT NULL,
    arp_gspphot FLOAT NULL,
    ebpminrp_gspphot FLOAT NULL
) ENGINE=InnoDB;

CREATE TABLE photometry_import_progress (
    shard CHAR(13) CHARACTER SET ascii NOT NULL PRIMARY KEY,
    source_md5 CHAR(32) CHARACTER SET ascii NOT NULL,
    ap_md5 CHAR(32) CHARACTER SET ascii NOT NULL,
    row_count INT UNSIGNED NOT NULL,
    n_bp INT UNSIGNED NOT NULL,
    n_rp INT UNSIGNED NOT NULL,
    n_a0 INT UNSIGNED NOT NULL,
    n_ag INT UNSIGNED NOT NULL,
    n_abp INT UNSIGNED NOT NULL,
    n_arp INT UNSIGNED NOT NULL,
    n_ebprp INT UNSIGNED NOT NULL,
    imported_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;

CREATE SQL SECURITY INVOKER VIEW gaia_source_multiband AS
SELECT s.*, p.phot_bp_mean_mag, p.phot_rp_mean_mag, p.azero_gspphot,
       p.ag_gspphot, p.abp_gspphot, p.arp_gspphot, p.ebpminrp_gspphot,
       (p.source_id IS NOT NULL) AS photometry_imported
FROM gaia_source AS s
LEFT JOIN gaia_photometry AS p ON s.source_id = p.source_id;
