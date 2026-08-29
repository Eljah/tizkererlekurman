# Imported Data Manifest

Created from the local scan of `D:\Java`. These files are copied into this project and are treated as local project data.

## osmsidewalk

- `data/imported/osmsidewalk/overpass-full.json`: broad Overpass extract used for OSM ways, walking graph, buildings, parks and forests.
- `data/imported/osmsidewalk/buildings.geojson`: building polygons from the sidewalk project cache.
- `data/imported/osmsidewalk/apartments.json`: OSM building apartment counts and tags.
- `data/imported/osmsidewalk/building_area.json`: cached building area metrics.
- `data/imported/osmsidewalk/matched.csv`: address/building matching output.
- `data/imported/osmsidewalk/addresses.csv`: cached address output.

Skipped: very large `intensity_*.bin` rasters from `osm-sidewalk-checker/osm-cache`; they are not building, flat-count, or path graph inputs for this calculation.

## Lebyazhye dedicated boundary extract

- `data/imported/lebyazhye-overpass-boundaries.json`: fresh Overpass extract for the expanded Zalesny, Yudino, Lebyazhye and Khlebozavodskaya-side forest/protected-area zone. It is the default input for the `lebyazhye` mode unless `--lebyazhye-geojson` is passed.

## kazan-parking-etl-http

- `data/imported/kazan-parking-etl-http/cache.json`: service geocoding/cache data.
- `data/imported/kazan-parking-etl-http/codificator-data.json`: local codificator data.
- `data/imported/kazan-parking-etl-http/codificator-geo.json`: local codificator geodata.
- `data/imported/kazan-parking-etl-http/nspd-parcels.json`: NSPD parcel cache.
- `data/imported/kazan-parking-etl-http/nspd-parcel-stats.json`: NSPD parcel statistics cache.
- `data/imported/kazan-parking-etl-http/tiles/`: copied map tile cache.

## zebraanomaly

- `data/imported/zebraanomaly/kazan-osm.json`: OSM road/crossing extract.
- `data/imported/zebraanomaly/overpass-query.ql`: source Overpass query.
- `data/imported/zebraanomaly/srtm/`: local SRTM height tiles.

## school-mapper

- `data/imported/school-mapper/kzn_schools_all.csv`: auxiliary geocoded school data.
