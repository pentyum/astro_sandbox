# Solar System reference data

`solar-bodies.tsv` contains the eight planets and twenty major moons. All orbital and orientation angles are in degrees. A day is 86,400 SI seconds.

## Orbits

The osculating elements are geometric and use **JD 2451545.0 TDB** (2000-01-01 12:00 TDB). Each planet is relative to the Sun's center. Each moon is relative to its parent's center. Every orbit uses the J2000 ecliptic and equinox, including the satellite orbits. The Horizons reference obliquity is 84381.448 arcseconds. `period_days` is the instantaneous two-body period for these particular elements. Propagation through years using fixed elements accumulates errors, especially for moons subject to perturbations. [Horizons API](https://ssd-api.jpl.nasa.gov/doc/horizons.html)

To reproduce a row, request its numeric `horizons_id` with `EPHEM_TYPE=ELEMENTS`, `CENTER=500@<parent ID>`, `TLIST=2451545.0`, `REF_SYSTEM=ICRF`, `REF_PLANE=ECLIPTIC`, `OUT_UNITS=KM-S`, and `CSV_FORMAT=YES`. Use the returned A, EC, IN, OM, W and MA values, and divide PR by 86400. The Horizons solutions on 2026-12-02 were DE441 (Mercury, Venus, Earth and Moon), mar099, jup365_merged, sat441l, ura184_merged and nep098_merged.

## Sizes and orientation

`mass_earth` is the ratio of the body's GM to Earth's GM from the DE440 constants kernel. `radius_km` is the published volumetric mean radius. [NAIF GM kernel](https://naif.jpl.nasa.gov/pub/naif/generic_kernels/pck/gm_de440.tpc) · [JPL planetary physical parameters](https://ssd.jpl.nasa.gov/planets/phys_par.html) · [JPL satellite physical parameters](https://ssd.jpl.nasa.gov/sats/phys_par/)

Pole right ascension, declination and prime meridian W are the J2000 epoch orientation from CSPICE `TIPBOD("J2000", id, 0)` with `pck00011.tpc`. **Pole RA/Dec refer to the celestial equator (ICRF).** W is measured from the ascending node of the body's equator on the ICRF equator, following the right-hand rule about the listed pole. In equatorial coordinates that node is `(-sin RA, cos RA, 0)`; Earth's pole degeneracy at J2000 uses RA=0. `spin_period_days` equals 360 divided by the signed linear prime-meridian rate in deg/day. Negative values rotate backwards around the tabulated pole. The two pole-rate columns give the secular polynomial terms in deg/Julian century. Time-dependent nutations and librations are represented at the epoch only. [NAIF planetary constants](https://naif.jpl.nasa.gov/pub/naif/generic_kernels/pck/pck00011.tpc)

## Reflection and temperature

`geometric_albedo` comes from the Horizons physical description returned for each target. It is a visible-light proxy for model brightness. Geometric albedo can exceed unity. `bond_albedo` represents globally integrated reflected power for thermal calculations. The `bond_source` column identifies each input.

- `NASA-fact` uses the target's NASA/NSSDCA planetary fact sheet. The two Cassini entries use measured Jupiter and Saturn energy budgets. [NASA fact sheets](https://nssdc.gsfc.nasa.gov/planetary/factsheet/) · [Jupiter](https://doi.org/10.1038/s41467-018-06107-2) · [Saturn](https://doi.org/10.1038/s41467-024-48969-9)
- `Pitman2010` uses the global Cassini results for five Saturnian moons. `Europa-Galileo2026` uses the mean thermophysical fit to Galileo observations. The other author-year labels identify the individual references tabulated by Basant et al. (2022), Table 5. [Pitman et al.](https://www.lpi.usra.edu/meetings/lpsc2010/pdf/2035.pdf) · [Europa](https://doi.org/10.1051/0004-6361/202660450) · [Compiled satellite references](https://doi.org/10.3847/1538-3881/ac6f58)
- `Iapetus-estimate` is a model estimate of 0.155, the equal-area average of the measured leading-hemisphere mean 0.06 and trailing-hemisphere mean 0.25. [Cassini and Voyager albedo map](https://www.sciencedirect.com/science/article/pii/S0019103510004902)

## Reference figures

The three semiaxes in kilometres follow the IAU body-fixed frame. The long equatorial axis is at zero longitude, the second is at 90° east and the third follows the pole. All 28 rows use the body-specific radii in NAIF PCK 00011, with one exception. The Moon uses the NASA Moon Fact Sheet's equatorial and polar radii (1738.1 and 1736.0 km). Equal axes in the source describe the adopted reference figure; they do not establish that the physical object is perfectly spherical. [NAIF reference semiaxes](https://naif.jpl.nasa.gov/pub/naif/generic_kernels/pck/pck00011.tpc) · [NASA Moon Fact Sheet](https://nssdc.gsfc.nasa.gov/planetary/factsheet/moonfact.html)
