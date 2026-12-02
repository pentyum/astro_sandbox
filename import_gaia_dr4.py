"""Import the first Gaia DR4 reference products used by the bounded observatory catalogue."""

import math
import subprocess

import duckdb

from import_catalogs import MYSQL, STAGE, fetch, verify_mount


BASE = "https://cdn.gea.esac.esa.int/Gaia/gdr4/"
NEAREST = "Performance_verification/NearestStarsDynamics"
# ESA _MD5SUM.txt and _data_file_sizes.txt for the 2026-12-02 release.
PRODUCTS = {
    NEAREST: ("NearestStarsDynamics", "a26f73d3d00f039c56039ea161b000d1", 657029, 1077),
    "Bright_stars/BrightSourceAstrometry": ("BrightSourceAstrometry_001", "1a6477e3db5dc2392c6154ec4b564ed2", 46300, 49),
    "Performance_verification/ResolvedPairOrbit": ("ResolvedPairOrbit", "8262de85705760e177ecb90177416f24", 161239, 480),
    "Performance_verification/GaiaExoplanetCandidates": ("GaiaExoplanetCandidates", "5f3b072697f807da3508e8888b473534", 129483, 9595),
}

# Keep all three fitted models independently. The complete VOParquet retains the
# uncertainties, parameter correlations and field metadata for subsequent analysis.
DYNAMICS_COLUMNS = """
    source_id dr3_source_id model_type common_name ref_epoch ra dec parallax parallax_error
    pmra pmdec rv_spect rv_spect_tot_error rv_astrom rv_astrom_error distance_pc
    g_mag bp_mag rp_mag sptype sptype_ref
""".split()


def sql_value(value):
    if value is None or isinstance(value, float) and not math.isfinite(value):
        return "NULL"
    if isinstance(value, str):
        return "X'" + value.encode().hex() + "'"
    return str(value)


def import_reference():
    verify_mount("astro_gaia")
    with duckdb.connect() as conn:
        for product, (name, digest, size, expected_rows) in PRODUCTS.items():
            path = STAGE / "gaia-dr4" / product / (name + ".parquet")
            path.parent.mkdir(parents=True, exist_ok=True)
            fetch(BASE + product + "/data/" + path.name, path, digest, size)
            count, = conn.execute("SELECT COUNT(*) FROM read_parquet(?)", [str(path)]).fetchone()
            if count != expected_rows:
                raise ValueError(f"Unexpected {product} row count: {count}")
            if product == NEAREST:
                nearest_file = str(path)
        columns = ",".join(DYNAMICS_COLUMNS)
        dynamics = conn.execute(f"SELECT {columns} FROM read_parquet(?)", [nearest_file]).fetchall()
        # The nearby catalogue repeats each object for several dynamical models.
        # Publish a type only if the identifiers, classification and literature reference agree.
        refs = conn.execute("""
            WITH per_dr4 AS (
                SELECT source_id, MIN(dr3_source_id) AS dr3_id,
                       MIN(sptype) AS spec, MIN(sptype_ref) AS bibcode,
                       COUNT(DISTINCT sptype)=1 AND COUNT(sptype)=COUNT(*) AND
                       COUNT(DISTINCT sptype_ref)=1 AND COUNT(sptype_ref)=COUNT(*) AS same_spectrum
                FROM read_parquet(?)
                GROUP BY source_id
                HAVING COUNT(DISTINCT dr3_source_id)=1 AND COUNT(dr3_source_id)=COUNT(*)
            )
            SELECT MIN(source_id), dr3_id, MIN(spec), MIN(bibcode)
            FROM per_dr4 WHERE dr3_id>0 GROUP BY dr3_id
            HAVING COUNT(*)=1 AND BOOL_AND(same_spectrum) AND MIN(spec)<>'' AND MIN(bibcode)<>''
            ORDER BY dr3_id
            """, [nearest_file]).fetchall()
    if not refs:
        raise ValueError("No unambiguous nearby-star spectra")
    values = ",\n".join(
        f"({dr4},{dr3},X'{spec.encode().hex()}',X'{bib.encode().hex()}')"
        for dr4, dr3, spec, bib in refs
    )
    mysql_columns = ",".join(f"`{name}`" for name in DYNAMICS_COLUMNS)
    fitted_rows = ",\n".join("(" + ",".join(map(sql_value, row)) + ")" for row in dynamics)
    # The observation service uses string keys (including non-Gaia designations).
    # Convert the integer to text; never compare catalogue IDs through a floating-point cast.
    sql = f"""
        CREATE TABLE IF NOT EXISTS dr4_nearest_stars_dynamics (
            source_id BIGINT NOT NULL, dr3_source_id BIGINT, model_type VARCHAR(8) NOT NULL,
            common_name VARCHAR(128), ref_epoch DOUBLE, ra DOUBLE, `dec` DOUBLE,
            parallax DOUBLE, parallax_error DOUBLE, pmra DOUBLE, pmdec DOUBLE,
            rv_spect DOUBLE, rv_spect_tot_error DOUBLE, rv_astrom DOUBLE, rv_astrom_error DOUBLE,
            distance_pc DOUBLE, g_mag DOUBLE, bp_mag DOUBLE, rp_mag DOUBLE,
            sptype VARCHAR(64), sptype_ref VARCHAR(64), PRIMARY KEY(source_id,model_type), KEY(dr3_source_id)
        ) ENGINE=InnoDB;
        CREATE TABLE IF NOT EXISTS dr4_nearby_spectrum (
            dr4_source_id BIGINT PRIMARY KEY, dr3_source_id BIGINT NOT NULL UNIQUE,
            spectral_type VARCHAR(64) NOT NULL, bibcode VARCHAR(64) NOT NULL
        ) ENGINE=InnoDB;
        START TRANSACTION;
        INSERT INTO dr4_nearest_stars_dynamics ({mysql_columns}) VALUES {fitted_rows}
            ON DUPLICATE KEY UPDATE source_id=dr4_nearest_stars_dynamics.source_id;
        INSERT INTO dr4_nearby_spectrum VALUES {values} AS new
            ON DUPLICATE KEY UPDATE spectral_type=new.spectral_type,bibcode=new.bibcode;
        UPDATE observer_star s JOIN dr4_nearby_spectrum n
            ON s.star_key=CAST(n.dr3_source_id AS CHAR)
            SET s.spec=n.spectral_type WHERE s.spec IS NULL OR s.spec='';
        SELECT ROW_COUNT();
        COMMIT;
    """
    result = subprocess.run(MYSQL + ["astro_gaia"], input=sql, text=True, capture_output=True)
    if result.returncode:
        raise RuntimeError(result.stderr.strip())
    print(f"{len(refs)} DR4/DR3 reference pairs. Newly filled spectral types: {result.stdout.strip()}")


if __name__ == "__main__":
    import_reference()
