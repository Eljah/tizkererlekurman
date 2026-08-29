# tizkererlekurman

Java 11/Maven pipeline for Kazan forest and park pedestrian accessibility.

The project works only with copied local inputs under `data/imported` and writes all generated artifacts to `data/output`.

## Build

```powershell
mvn -DskipTests package
```

## Run full calculation

```powershell
D:\Java\jdk-11.0.15\bin\java.exe -Xmx6g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar
```

## Smoke test

```powershell
D:\Java\jdk-11.0.15\bin\java.exe -Xmx2g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar --limit-houses 500 --sample-step-m 250 --lebyazhye-sample-step-m 20 --image-width 1400 --image-height 1200
```

## Main outputs

For both modes, `all-forest-park` and `lebyazhye`, the tool generates:

- `<mode>-entrances.csv`: entry points on the forest/park edge and their weights.
- `<mode>-house-assignments.csv`: residential building to nearest entry assignment within 5 km.
- `<mode>-areas.geojson`: forest/park polygons with aggregated weights.
- `<mode>-entry-trees.geojson`: pedestrian path tree lines from entries to assigned houses.
- `<mode>.png`: visualization with weighted green forest edges and blue route trees.

The log file is written to `logs/tizkererlekurman-<timestamp>.log` and the same stage/progress messages are printed to the console.

## Notes

The Lebyazhye mode must use OOPT boundaries, not generic OSM forest/park/wood polygons. Provide the official or curated OOPT boundary as GeoJSON when available:

```powershell
D:\Java\jdk-11.0.15\bin\java.exe -Xmx6g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar --lebyazhye-geojson path\to\oopt-lebyazhye.geojson
```

If no GeoJSON is provided, the pipeline only accepts protected-area/nature-reserve objects from `data/imported/lebyazhye-overpass-boundaries.json`. It intentionally does not fall back to ordinary OSM green areas, because that produced misleading routes into non-OOPT polygons.

Current default: when `data/imported/lebyazhye-oopt-user-parcels.geojson` exists, `lebyazhye` uses that strict cadastral layer first. It is generated from `data/imported/lebyazhye-parcels-user-list.txt`:

```powershell
D:\Java\jdk-11.0.15\bin\java.exe -Xmx4g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar --extract-lebyazhye-parcels true
```
