# tizkererlekurman report

## What was created

New Maven/Java 11 project:

`D:\Java\tizkererlekurman`

The tool calculates two datasets:

- `all-forest-park`: all local OSM forest, wood, park, garden, recreation and protected-area polygons.
- `lebyazhye`: OOPT boundary mode. It uses only an explicit/cached OOPT GeoJSON or protected-area objects, and no longer substitutes generic OSM forest/park/wood polygons.

## Imported local data

Copied into this project, not used through old project paths:

- `data/imported/osmsidewalk/overpass-full.json`
- `data/imported/osmsidewalk/buildings.geojson`
- `data/imported/osmsidewalk/apartments.json`
- `data/imported/osmsidewalk/building_area.json`
- `data/imported/osmsidewalk/matched.csv`
- `data/imported/osmsidewalk/addresses.csv`
- `data/imported/kazan-parking-etl-http/cache.json`
- `data/imported/kazan-parking-etl-http/codificator-data.json`
- `data/imported/kazan-parking-etl-http/codificator-geo.json`
- `data/imported/kazan-parking-etl-http/nspd-parcels.json`
- `data/imported/kazan-parking-etl-http/nspd-parcel-stats.json`
- `data/imported/kazan-parking-etl-http/tiles/`
- `data/imported/zebraanomaly/kazan-osm.json`
- `data/imported/zebraanomaly/overpass-query.ql`
- `data/imported/zebraanomaly/srtm/`
- `data/imported/school-mapper/kzn_schools_all.csv`
- `data/imported/lebyazhye-overpass-boundaries.json`
- `data/imported/lebyazhye-official-doc.html`
- `data/imported/lebyazhye-official-2024-doc.html`
- `data/imported/lebyazhye-official-2024-api.json`

Skipped intentionally: large `intensity_*.bin` rasters from `osm-sidewalk-checker/osm-cache`, because they are not house, flat count, or walking graph resources for this calculation.

## Algorithm

1. Parse local Overpass JSON.
2. Extract residential building polygons and flat counts from `building:flats` plus imported apartment hints.
3. Extract forest/park/protected polygons from OSM tags.
4. Build walking graph from pedestrian and walkable road ways.
5. For `all-forest-park`, sample polygon boundaries, snap boundary samples to nearby graph nodes and deduplicate them as entry points. Default sampling step is now 6 m, 20 times denser than the earlier 120 m pass.
6. For `lebyazhye`, create entry points only where the walkable graph crosses/touches the OOPT boundary. Generic OSM green areas are not accepted as the Lebyazhye layer.
7. Run multi-source Dijkstra from all entry points with a 5000 m cutoff.
8. Assign each residential building to the nearest reachable entry.
9. Weight each entry by summed flats of assigned houses, defaulting unknown flat count to 1.
10. Write CSV, GeoJSON and PNG visualization outputs. PNG defaults are now 8800x7200.

## Latest corrected full run result

Run command:

```powershell
& 'D:\Java\jdk-11.0.15\bin\java.exe' -Xmx6g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar
```

Corrected run command:

```powershell
& 'D:\Java\jdk-11.0.15\bin\java.exe' -Xmx6g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar
```

Result after disabling OSM green-area fallback in `lebyazhye`:

- OSM elements loaded: 233243.
- Residential buildings: 128869.
- Walkable ways used: 54343.
- Graph nodes: 224014.
- Graph edges: 251799.
- Forest/park polygons: 4457.
- `all-forest-park` entries: 39969.
- `all-forest-park` assigned houses: 123246.
- `all-forest-park.png`: 8800x7200, 16324590 bytes.
- `lebyazhye` source: protected-area objects from `data/imported/lebyazhye-overpass-boundaries.json`.
- `lebyazhye` polygons: 1.
- `lebyazhye` entries: 9.
- `lebyazhye` assigned houses: 2461.
- `lebyazhye.png`: 8800x7200, 1449638 bytes.
- Log: `logs/tizkererlekurman-20260829-103553.log`.

Important data gap: the local Overpass source does not contain the full 2024 OOPT Lebyazhye boundary. After strict filtering it contains only `way/70039065`, `Юдинский заповедник`. The previous 249-polygon result was incorrect because it mixed ordinary OSM forest/wood/park polygons into the OOPT mode.

## Earlier run result superseded

The earlier run used a fallback from the broad local OSM extract and is superseded. It found only 13 Lebyazhye polygons and missed important quarters around Zalesny, Yudino and Khlebozavodskaya.

Earlier result:

- OSM elements loaded: 233243.
- Residential buildings: 128869.
- Walkable ways used: 54343.
- Graph nodes: 224014.
- Graph edges: 251799.
- Forest/park polygons: 4457.
- `all-forest-park` entries: 24779.
- `all-forest-park` assigned houses: 123090.
- `lebyazhye` polygons: 13.
- `lebyazhye` entries: 315.
- `lebyazhye` assigned houses: 4125.

## Cadastral data check

Checked `data/imported/kazan-parking-etl-http/nspd-parcels.json` and `data/imported/kazan-parking-etl-http/nspd-parcel-stats.json` for OOPT/protected-area markers and related Russian keywords. The cached cadastral data used here is house-centric: `address`, `flats`, `parcelCadastral`, `lat`, `lon`, `houseGeomGeoJson`, `parcelAreaSqm`, `parcelGeomGeoJson`, `flatsPerParcelArea`. It does not contain land-use/category/restriction descriptions sufficient to infer OOPT membership.

The 2009/2017 official document lists 16 cadastral numbers related to the earlier boundary scheme. None of those numbers were present in the copied local `nspd-parcels.json`. The 2024 official document says the boundary coordinates are not published on the official portal, so they were not available from the public HTML/API response cached here.

## User cadastral Lebyazhye layer

The user provided a strict parcel list for the current Lebyazhye mode. Direct structural search in the copied house-related cadastral cache found 0 matching `parcelCadastral` records for all listed parcels, so the project fetched and cached dedicated NSPD geoportal responses under `data/imported/nspd-lebyazhye-search/`.

Generated strict layer:

- `data/imported/lebyazhye-parcels-user-list.txt`
- `data/imported/lebyazhye-oopt-user-parcels.geojson`
- `data/imported/lebyazhye-parcel-fetch-report.csv`
- `data/imported/lebyazhye-oopt-hypotheses.md`

All 22 requested parcels were found with geometry after adding `16:50:000000:30563`. Some parcels are multipolygons, so the calculation loaded 25 polygons.

Before the dedicated NSPD fetch, the copied house-centric `nspd-parcels.json` and `nspd-parcel-stats.json` contained 0 of these parcels as `parcelCadastral`. The older raw WMS cache `data/imported/kazan-parking-etl-http/cache.json` contained one exact listed parcel as a cached feature: `16:00:000000:68409`.

Latest run using only `data/imported/lebyazhye-oopt-user-parcels.geojson`:

- `lebyazhye` polygons: 25.
- `lebyazhye` boundary-crossing entries: 480.
- `lebyazhye` assigned houses: 8186.
- `lebyazhye.png`: 8800x7200, 3081150 bytes.
- Log: `logs/tizkererlekurman-20260829-112926.log`.

Rendering note: the PNG renderer now preserves equal meters-per-pixel scale horizontally and vertically by expanding the map bounds to the image aspect ratio before projecting to pixels. The Lebyazhye green gradient is now rendered as one continuous territory-wide heat surface clipped to all Lebyazhye cadastral polygons, not as isolated circular halos per entry.

Hypothesis groups are written to `data/imported/lebyazhye-oopt-hypotheses.md`:

- explicit Lebyazhye/OOPT permitted use;
- nature protection permitted use;
- water objects plus nature context;
- Lebyazhye mentioned in address/context.

## Generated files

- `data/output/all-forest-park-entrances.csv`
- `data/output/all-forest-park-house-assignments.csv`
- `data/output/all-forest-park-areas.geojson`
- `data/output/all-forest-park-entry-trees.geojson`
- `data/output/all-forest-park.png`
- `data/output/lebyazhye-entrances.csv`
- `data/output/lebyazhye-house-assignments.csv`
- `data/output/lebyazhye-areas.geojson`
- `data/output/lebyazhye-entry-trees.geojson`
- `data/output/lebyazhye.png`
- `logs/tizkererlekurman-20260829-103553.log`

## OOPT boundary note

External check found that official/curated OOPT boundary datasets exist outside the original local caches. NextGIS lists Kazan OOPT polygon layers from OpenStreetMap and IAS OOPT Russia sources. The tool supports replacing the dedicated Lebyazhye extract with a clean OOPT GeoJSON:

```powershell
java -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar --lebyazhye-geojson path\to\oopt-lebyazhye.geojson
```
