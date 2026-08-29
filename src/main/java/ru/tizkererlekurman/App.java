package ru.tizkererlekurman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.linearref.LengthIndexedLine;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Paint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class App {
    static final GeometryFactory GEOMETRY = new GeometryFactory();
    static final ObjectMapper JSON = new ObjectMapper();
    static final double EARTH_RADIUS = 6378137.0;
    static final double LEBYAZHYE_LON = 48.973;
    static final double LEBYAZHYE_LAT = 55.834;

    public static void main(String[] args) throws Exception {
        Config config = Config.parse(args);
        if (config.extractLebyazhyeParcels) {
            ParcelExtractor.run(config);
            return;
        }
        Files.createDirectories(config.outputDir);
        Files.createDirectories(config.logDir);

        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path logPath = config.logDir.resolve("tizkererlekurman-" + stamp + ".log");
        try (Log log = new Log(logPath)) {
            new Pipeline(config, log).run();
        }
    }

    static final class Pipeline {
        final Config config;
        final Log log;
        OsmData osm;
        Graph graph;
        List<House> houses;
        Map<Long, Integer> apartmentHints;

        Pipeline(Config config, Log log) {
            this.config = config;
            this.log = log;
        }

        void run() throws Exception {
            log.stage("0%", "Start. Project root: " + Path.of("").toAbsolutePath());
            log.stage("2%", "Input OSM: " + config.osmPath.toAbsolutePath());
            osm = OsmData.load(config.osmPath, log);

            log.stage("12%", "Loading apartment hints: " + config.apartmentHintsPath);
            apartmentHints = loadApartmentHints(config.apartmentHintsPath);
            log.stage("16%", "Apartment hints loaded: " + apartmentHints.size());

            log.stage("18%", "Extracting residential buildings");
            houses = extractHouses(osm, apartmentHints);
            if (config.limitHouses > 0 && houses.size() > config.limitHouses) {
                houses = new ArrayList<>(houses.subList(0, config.limitHouses));
                log.stage("20%", "House limit enabled, using first " + houses.size() + " houses");
            } else {
                log.stage("20%", "Residential buildings: " + houses.size());
            }

            log.stage("24%", "Building pedestrian graph");
            graph = Graph.fromOsm(osm, log);
            graph.buildIndex();
            log.stage("35%", "Graph nodes: " + graph.nodes.size() + ", edges: " + graph.edgeCount());

            List<AreaObject> allAreas = extractAreas(osm, AreaMode.ALL, null);
            log.stage("42%", "Forest/park polygons: " + allAreas.size());
            runMode("all-forest-park", allAreas, EntryStrategy.SAMPLED_BOUNDARY, config.sampleStepMeters, "55%");

            List<AreaObject> lebyazhye;
            Path userParcelGeoJson = config.importedDir.resolve("lebyazhye-oopt-user-parcels.geojson");
            if (config.lebyazhyeGeoJson != null) {
                log.stage(null, "Lebyazhye source: explicit GeoJSON " + config.lebyazhyeGeoJson.toAbsolutePath());
                lebyazhye = loadAreasFromGeoJson(config.lebyazhyeGeoJson, "lebyazhye-oopt");
            } else if (Files.exists(userParcelGeoJson)) {
                log.stage(null, "Lebyazhye source: strict user cadastral parcel GeoJSON " + userParcelGeoJson.toAbsolutePath());
                lebyazhye = loadAreasFromGeoJson(userParcelGeoJson, "lebyazhye-oopt");
            } else if (Files.exists(config.lebyazhyeOsmPath)) {
                log.stage(null, "Lebyazhye source: protected-area objects from " + config.lebyazhyeOsmPath.toAbsolutePath());
                OsmData lebyazhyeOsm = OsmData.load(config.lebyazhyeOsmPath, log);
                lebyazhye = extractProtectedAreas(lebyazhyeOsm);
            } else {
                Path defaultGeoJson = Path.of("data/imported/lebyazhye-oopt.geojson");
                if (Files.exists(defaultGeoJson)) {
                    log.stage(null, "Lebyazhye source: cached OOPT GeoJSON " + defaultGeoJson.toAbsolutePath());
                    lebyazhye = loadAreasFromGeoJson(defaultGeoJson, "lebyazhye-oopt");
                } else {
                    throw new IllegalStateException("Lebyazhye mode requires OOPT boundaries. Provide --lebyazhye-geojson or cache data/imported/lebyazhye-oopt.geojson; OSM forest/park fallback is disabled.");
                }
            }
            log.stage("68%", "Lebyazhye/OOPT polygons: " + lebyazhye.size());
            runMode("lebyazhye", lebyazhye, EntryStrategy.BOUNDARY_CROSSINGS, config.lebyazhyeSampleStepMeters, "82%");

            log.stage("100%", "Done. Generated files are in " + config.outputDir.toAbsolutePath());
        }

        void runMode(String mode, List<AreaObject> areas, EntryStrategy entryStrategy, double sampleStepMeters, String progressAfter) throws Exception {
            if (areas.isEmpty()) {
                log.stage(progressAfter, "Mode " + mode + ": no areas found, writing empty files");
                AnalysisResult empty = new AnalysisResult(mode, List.of(), List.of(), List.of(), areas);
                OutputWriter.write(config.outputDir, empty, log);
                return;
            }

            log.stage(null, "Mode " + mode + ": creating entry points via " + entryStrategy.label);
            List<Entry> entries = entryStrategy == EntryStrategy.BOUNDARY_CROSSINGS
                    ? createBoundaryCrossingEntries(mode, areas, graph, config.snapDistanceMeters, log)
                    : createEntries(mode, areas, graph, sampleStepMeters, config.snapDistanceMeters);
            log.stage(null, "Mode " + mode + ": entry points after graph snap/dedup: " + entries.size());

            log.stage(null, "Mode " + mode + ": running multi-source Dijkstra up to " + config.maxDistanceMeters + " m");
            RoutingResult routing = graph.multiSourceDijkstra(entries, config.maxDistanceMeters, log);

            log.stage(null, "Mode " + mode + ": assigning houses to nearest reachable entry");
            List<Assignment> assignments = assignHouses(mode, houses, entries, routing, graph, config.maxDistanceMeters);

            log.stage(null, "Mode " + mode + ": building route trees");
            List<RouteLine> routes = buildRoutes(mode, assignments, routing, graph);

            log.stage(null, "Mode " + mode + ": writing CSV, GeoJSON, PNG");
            AnalysisResult result = new AnalysisResult(mode, entries, assignments, routes, areas);
            OutputWriter.write(config.outputDir, result, log);
            Renderer.render(config.outputDir.resolve(mode + ".png"), result, config.imageWidth, config.imageHeight);
            log.stage(progressAfter, "Mode " + mode + " complete. Assignments: " + assignments.size()
                    + ", PNG: " + config.outputDir.resolve(mode + ".png").toAbsolutePath()
                    + " (" + config.imageWidth + "x" + config.imageHeight + ")");
        }
    }

    static Map<Long, Integer> loadApartmentHints(Path path) throws IOException {
        Map<Long, Integer> hints = new HashMap<>();
        if (!Files.exists(path)) {
            return hints;
        }
        JsonNode root = JSON.readTree(path.toFile());
        for (JsonNode element : root.path("elements")) {
            long id = element.path("id").asLong(-1);
            int flats = parseFirstInt(element.path("tags").path("building:flats").asText(""));
            if (id > 0 && flats > 0) {
                hints.put(id, flats);
            }
        }
        return hints;
    }

    static List<House> extractHouses(OsmData osm, Map<Long, Integer> hints) {
        List<House> result = new ArrayList<>();
        for (OsmElement e : osm.elements) {
            if (!"way".equals(e.type) || e.tags == null || !e.tags.containsKey("building")) {
                continue;
            }
            String building = tag(e, "building").toLowerCase(Locale.ROOT);
            boolean residential = Set.of("apartments", "residential", "house", "detached", "terrace",
                    "semidetached_house", "dormitory", "yes").contains(building)
                    || e.tags.containsKey("addr:housenumber")
                    || e.tags.containsKey("building:flats");
            if (!residential) {
                continue;
            }
            Polygon polygon = polygonFromLonLat(e.lonLat);
            if (polygon == null || polygon.getArea() < 10) {
                continue;
            }
            int flats = firstPositive(
                    parseFirstInt(tag(e, "building:flats")),
                    parseFirstInt(tag(e, "addr:flats")),
                    parseFirstInt(tag(e, "flats")),
                    hints.getOrDefault(e.id, 0));
            if (flats <= 0) {
                flats = 1;
            }
            Point c = polygon.getCentroid();
            result.add(new House(e.id, c.getX(), c.getY(), unprojectLon(c.getX(), c.getY()),
                    unprojectLat(c.getY()), flats, tag(e, "building")));
        }
        return result;
    }

    static List<AreaObject> extractAreas(OsmData osm, AreaMode mode, List<AreaObject> allAreas) {
        if (mode == AreaMode.LEBYAZHYE && allAreas != null) {
            List<AreaObject> named = allAreas.stream().filter(App::isLebyazhyeArea).collect(Collectors.toList());
            if (!named.isEmpty()) {
                return named;
            }
            double cx = projectLon(LEBYAZHYE_LON);
            double cy = projectLat(LEBYAZHYE_LAT);
            return allAreas.stream()
                    .filter(a -> a.geometry.distance(GEOMETRY.createPoint(new Coordinate(cx, cy))) < 5000)
                    .filter(a -> tagValue(a.tags, "landuse").equals("forest")
                            || tagValue(a.tags, "natural").equals("wood")
                            || a.tags.containsKey("protect_class")
                            || tagValue(a.tags, "boundary").equals("protected_area"))
                    .collect(Collectors.toList());
        }

        List<AreaObject> areas = new ArrayList<>();
        for (OsmElement e : osm.elements) {
            if (!("way".equals(e.type) || "relation".equals(e.type)) || e.tags == null) {
                continue;
            }
            if (!isForestOrPark(e.tags)) {
                continue;
            }
            Polygon polygon = polygonFromLonLat(e.lonLat);
            if (polygon == null || polygon.getArea() < 1000) {
                continue;
            }
            AreaObject area = new AreaObject(e.type + "/" + e.id, tag(e, "name"), e.tags, polygon);
            if (mode == AreaMode.ALL || isLebyazhyeArea(area)) {
                areas.add(area);
            }
        }
        return areas;
    }

    static List<AreaObject> extractProtectedAreas(OsmData osm) {
        List<AreaObject> areas = new ArrayList<>();
        Point center = GEOMETRY.createPoint(new Coordinate(projectLon(LEBYAZHYE_LON), projectLat(LEBYAZHYE_LAT)));
        for (OsmElement e : osm.elements) {
            if (!("way".equals(e.type) || "relation".equals(e.type)) || e.tags == null) {
                continue;
            }
            if (!isProtectedArea(e.tags)) {
                continue;
            }
            Polygon polygon = polygonFromLonLat(e.lonLat);
            if (polygon == null || polygon.getArea() < 1000) {
                continue;
            }
            if (polygon.distance(center) > 18000 || polygon.getArea() > 80_000_000) {
                continue;
            }
            areas.add(new AreaObject(e.type + "/" + e.id, tag(e, "name"), e.tags, polygon));
        }
        return areas;
    }

    static List<AreaObject> loadAreasFromGeoJson(Path path, String prefix) throws IOException {
        List<AreaObject> areas = new ArrayList<>();
        JsonNode root = JSON.readTree(path.toFile());
        int i = 0;
        for (JsonNode feature : root.path("features")) {
            JsonNode geometry = feature.path("geometry");
            Map<String, String> tags = new HashMap<>();
            feature.path("properties").fields().forEachRemaining(f -> tags.put(f.getKey(), f.getValue().asText()));
            String type = geometry.path("type").asText("");
            if ("Polygon".equalsIgnoreCase(type)) {
                Polygon polygon = polygonFromGeoJsonCoordinates(geometry.path("coordinates"));
                if (polygon != null) {
                    areas.add(new AreaObject(prefix + "-" + (++i), tags.getOrDefault("name", prefix), tags, polygon));
                }
            } else if ("MultiPolygon".equalsIgnoreCase(type)) {
                for (JsonNode polygonCoordinates : geometry.path("coordinates")) {
                    Polygon polygon = polygonFromGeoJsonCoordinates(polygonCoordinates);
                    if (polygon != null) {
                        areas.add(new AreaObject(prefix + "-" + (++i), tags.getOrDefault("name", prefix), tags, polygon));
                    }
                }
            }
        }
        return areas;
    }

    static Polygon polygonFromGeoJsonCoordinates(JsonNode coordinates) {
        List<LonLat> ring = new ArrayList<>();
        for (JsonNode pair : coordinates.path(0)) {
            ring.add(new LonLat(pair.get(0).asDouble(), pair.get(1).asDouble()));
        }
        return polygonFromLonLat(ring);
    }

    static List<Entry> createEntries(String mode, List<AreaObject> areas, Graph graph, double sampleStep, double snapDistance) {
        Map<Integer, Entry> byNode = new HashMap<>();
        int nextId = 1;
        for (AreaObject area : areas) {
            LengthIndexedLine line = new LengthIndexedLine(area.geometry.getExteriorRing());
            double end = line.getEndIndex();
            for (double d = 0; d <= end; d += Math.max(20, sampleStep)) {
                Coordinate c = line.extractPoint(d);
                Nearest nearest = graph.nearest(c.x, c.y, snapDistance);
                if (nearest == null) {
                    continue;
                }
                Entry existing = byNode.get(nearest.nodeId);
                if (existing == null) {
                    GraphNode node = graph.nodes.get(nearest.nodeId);
                    Entry entry = new Entry(mode + "-e" + nextId++, nearest.nodeId, area.id,
                            node.x, node.y, unprojectLon(node.x, node.y), unprojectLat(node.y));
                    byNode.put(nearest.nodeId, entry);
                } else if (!existing.areaIds.contains(area.id)) {
                    existing.areaIds.add(area.id);
                }
            }
        }
        return new ArrayList<>(byNode.values());
    }

    static List<Entry> createBoundaryCrossingEntries(String mode, List<AreaObject> areas, Graph graph,
                                                     double snapDistance, Log log) {
        Map<Integer, Entry> byNode = new HashMap<>();
        int nextId = 1;
        int areasDone = 0;
        for (AreaObject area : areas) {
            areasDone++;
            Geometry boundary = area.geometry.getBoundary();
            Envelope env = new Envelope(area.geometry.getEnvelopeInternal());
            env.expandBy(snapDistance);
            int createdBefore = byNode.size();
            for (GraphNode from : graph.nodes) {
                for (GraphEdge edge : from.edges) {
                    if (from.id >= edge.to) {
                        continue;
                    }
                    GraphNode to = graph.nodes.get(edge.to);
                    if (!env.intersects(from.x, from.y) && !env.intersects(to.x, to.y)) {
                        continue;
                    }
                    boolean fromInside = area.geometry.covers(GEOMETRY.createPoint(new Coordinate(from.x, from.y)));
                    boolean toInside = area.geometry.covers(GEOMETRY.createPoint(new Coordinate(to.x, to.y)));
                    LineString segment = GEOMETRY.createLineString(new Coordinate[]{
                            new Coordinate(from.x, from.y), new Coordinate(to.x, to.y)
                    });
                    if (fromInside == toInside && segment.distance(boundary) > 1.5) {
                        continue;
                    }
                    GraphNode node = boundary.distance(GEOMETRY.createPoint(new Coordinate(from.x, from.y)))
                            <= boundary.distance(GEOMETRY.createPoint(new Coordinate(to.x, to.y))) ? from : to;
                    Nearest nearest = graph.nearest(node.x, node.y, snapDistance);
                    if (nearest == null) {
                        continue;
                    }
                    Entry existing = byNode.get(nearest.nodeId);
                    if (existing == null) {
                        GraphNode snapped = graph.nodes.get(nearest.nodeId);
                        Entry entry = new Entry(mode + "-e" + nextId++, nearest.nodeId, area.id,
                                snapped.x, snapped.y, unprojectLon(snapped.x, snapped.y), unprojectLat(snapped.y));
                        byNode.put(nearest.nodeId, entry);
                    } else if (!existing.areaIds.contains(area.id)) {
                        existing.areaIds.add(area.id);
                    }
                }
            }
            log.stage(null, "Boundary crossings processed: " + areasDone + " / " + areas.size()
                    + ", entries added for area: " + (byNode.size() - createdBefore));
        }
        return new ArrayList<>(byNode.values());
    }

    static List<Assignment> assignHouses(String mode, List<House> houses, List<Entry> entries, RoutingResult routing, Graph graph,
                                         double maxDistanceMeters) {
        Map<String, Entry> byId = new HashMap<>();
        for (Entry entry : entries) {
            byId.put(entry.id, entry);
        }
        List<Assignment> result = new ArrayList<>();
        int done = 0;
        for (House house : houses) {
            done++;
            Nearest nearest = graph.nearest(house.x, house.y, 300);
            if (nearest == null) {
                continue;
            }
            String entryId = routing.sourceEntryId[nearest.nodeId];
            if (entryId == null || routing.distance[nearest.nodeId] > maxDistanceMeters) {
                continue;
            }
            Entry entry = byId.get(entryId);
            if (entry == null) {
                continue;
            }
            entry.houseCount++;
            entry.weight += house.flats;
            result.add(new Assignment(mode, house, entry, nearest.nodeId, routing.distance[nearest.nodeId]));
            if (done % 5000 == 0) {
                System.out.print("");
            }
        }
        return result;
    }

    static List<RouteLine> buildRoutes(String mode, List<Assignment> assignments, RoutingResult routing, Graph graph) {
        List<RouteLine> lines = new ArrayList<>();
        for (Assignment assignment : assignments) {
            List<GraphNode> path = new ArrayList<>();
            int node = assignment.graphNodeId;
            int guard = 0;
            while (node >= 0 && guard++ < 20000) {
                path.add(graph.nodes.get(node));
                int parent = routing.parent[node];
                if (parent == node || parent < 0) {
                    break;
                }
                node = parent;
            }
            if (path.size() > 1) {
                lines.add(new RouteLine(mode, assignment.house.id, assignment.entry.id, assignment.entry.weight, path));
            }
        }
        return lines;
    }

    static final class OsmData {
        final List<OsmElement> elements;

        OsmData(List<OsmElement> elements) {
            this.elements = elements;
        }

        static OsmData load(Path path, Log log) throws IOException {
            JsonNode root = JSON.readTree(path.toFile());
            List<OsmElement> elements = new ArrayList<>();
            Map<Long, LonLat> nodes = new HashMap<>();
            int total = root.path("elements").size();
            int index = 0;
            for (JsonNode e : root.path("elements")) {
                index++;
                String type = e.path("type").asText();
                long id = e.path("id").asLong(-1);
                Map<String, String> tags = readTags(e.path("tags"));
                if ("node".equals(type)) {
                    nodes.put(id, new LonLat(e.path("lon").asDouble(), e.path("lat").asDouble()));
                    elements.add(new OsmElement(type, id, tags, List.of()));
                } else {
                    List<LonLat> lonLat = readGeometry(e.path("geometry"));
                    if (lonLat.isEmpty() && e.has("nodes")) {
                        for (JsonNode ref : e.path("nodes")) {
                            LonLat c = nodes.get(ref.asLong());
                            if (c != null) {
                                lonLat.add(c);
                            }
                        }
                    }
                    elements.add(new OsmElement(type, id, tags, lonLat));
                }
                if (index % 100000 == 0) {
                    log.stage(null, "Parsed OSM elements: " + index + " / " + total);
                }
            }
            log.stage("10%", "OSM elements loaded: " + elements.size());
            return new OsmData(elements);
        }
    }

    static final class Graph {
        final List<GraphNode> nodes = new ArrayList<>();
        final Map<String, Integer> nodeByKey = new HashMap<>();
        SpatialIndex<Integer> index;

        static Graph fromOsm(OsmData osm, Log log) {
            Graph graph = new Graph();
            int ways = 0;
            for (OsmElement e : osm.elements) {
                if (!"way".equals(e.type) || e.lonLat.size() < 2 || !isWalkable(e.tags)) {
                    continue;
                }
                ways++;
                int previous = -1;
                for (LonLat ll : e.lonLat) {
                    int node = graph.node(ll.lon, ll.lat);
                    if (previous >= 0 && previous != node) {
                        graph.edge(previous, node);
                    }
                    previous = node;
                }
            }
            log.stage(null, "Walkable ways used: " + ways);
            return graph;
        }

        int node(double lon, double lat) {
            String key = Math.round(lon * 10_000_000d) + ":" + Math.round(lat * 10_000_000d);
            Integer id = nodeByKey.get(key);
            if (id != null) {
                return id;
            }
            int newId = nodes.size();
            nodes.add(new GraphNode(newId, projectLon(lon), projectLat(lat), new ArrayList<>()));
            nodeByKey.put(key, newId);
            return newId;
        }

        void edge(int a, int b) {
            GraphNode na = nodes.get(a);
            GraphNode nb = nodes.get(b);
            double distance = Math.hypot(na.x - nb.x, na.y - nb.y);
            if (distance <= 0 || distance > 2000) {
                return;
            }
            na.edges.add(new GraphEdge(b, distance));
            nb.edges.add(new GraphEdge(a, distance));
        }

        int edgeCount() {
            int count = 0;
            for (GraphNode node : nodes) {
                count += node.edges.size();
            }
            return count / 2;
        }

        void buildIndex() {
            index = new SpatialIndex<>(100);
            for (GraphNode node : nodes) {
                index.add(node.x, node.y, node.id);
            }
        }

        Nearest nearest(double x, double y, double maxDistance) {
            SpatialHit<Integer> hit = index.nearest(x, y, maxDistance);
            if (hit == null) {
                return null;
            }
            return new Nearest(hit.value, hit.distance);
        }

        RoutingResult multiSourceDijkstra(List<Entry> entries, double maxDistance, Log log) {
            double[] distance = new double[nodes.size()];
            int[] parent = new int[nodes.size()];
            String[] source = new String[nodes.size()];
            Arrays.fill(distance, Double.POSITIVE_INFINITY);
            Arrays.fill(parent, -1);
            PriorityQueue<State> pq = new PriorityQueue<>(Comparator.comparingDouble(s -> s.distance));
            for (Entry entry : entries) {
                distance[entry.graphNodeId] = 0;
                parent[entry.graphNodeId] = entry.graphNodeId;
                source[entry.graphNodeId] = entry.id;
                pq.add(new State(entry.graphNodeId, 0));
            }
            int settled = 0;
            while (!pq.isEmpty()) {
                State s = pq.poll();
                if (s.distance != distance[s.nodeId] || s.distance > maxDistance) {
                    continue;
                }
                settled++;
                if (settled % 25000 == 0) {
                    log.stage(null, "Dijkstra settled graph nodes within limit: " + settled);
                }
                for (GraphEdge edge : nodes.get(s.nodeId).edges) {
                    double nd = s.distance + edge.distance;
                    if (nd < distance[edge.to] && nd <= maxDistance) {
                        distance[edge.to] = nd;
                        parent[edge.to] = s.nodeId;
                        source[edge.to] = source[s.nodeId];
                        pq.add(new State(edge.to, nd));
                    }
                }
            }
            log.stage(null, "Dijkstra complete. Reached nodes: " + settled);
            return new RoutingResult(distance, parent, source);
        }
    }

    static final class OutputWriter {
        static void write(Path dir, AnalysisResult result, Log log) throws IOException {
            Files.createDirectories(dir);
            writeEntrances(dir.resolve(result.mode + "-entrances.csv"), result.entries);
            writeAssignments(dir.resolve(result.mode + "-house-assignments.csv"), result.assignments);
            writeAreas(dir.resolve(result.mode + "-areas.geojson"), result);
            writeTrees(dir.resolve(result.mode + "-entry-trees.geojson"), result.routes);
            log.stage(null, "Files written for " + result.mode + ": "
                    + dir.resolve(result.mode + "-entrances.csv").toAbsolutePath() + ", "
                    + dir.resolve(result.mode + "-house-assignments.csv").toAbsolutePath() + ", "
                    + dir.resolve(result.mode + "-areas.geojson").toAbsolutePath() + ", "
                    + dir.resolve(result.mode + "-entry-trees.geojson").toAbsolutePath());
        }

        static void writeEntrances(Path path, List<Entry> entries) throws IOException {
            try (PrintWriter out = writer(path)) {
                out.println("entry_id,lon,lat,weight,house_count,area_ids");
                for (Entry e : entries) {
                    out.printf(Locale.US, "%s,%.8f,%.8f,%d,%d,%s%n",
                            e.id, e.lon, e.lat, e.weight, e.houseCount, quote(String.join("|", e.areaIds)));
                }
            }
        }

        static void writeAssignments(Path path, List<Assignment> assignments) throws IOException {
            try (PrintWriter out = writer(path)) {
                out.println("mode,house_id,house_lon,house_lat,flats,entry_id,entry_lon,entry_lat,distance_m");
                for (Assignment a : assignments) {
                    out.printf(Locale.US, "%s,%d,%.8f,%.8f,%d,%s,%.8f,%.8f,%.1f%n",
                            a.mode, a.house.id, a.house.lon, a.house.lat, a.house.flats,
                            a.entry.id, a.entry.lon, a.entry.lat, a.distanceMeters);
                }
            }
        }

        static void writeAreas(Path path, AnalysisResult result) throws IOException {
            Map<String, Long> areaWeight = new HashMap<>();
            for (Entry e : result.entries) {
                for (String areaId : e.areaIds) {
                    areaWeight.merge(areaId, e.weight, Long::sum);
                }
            }
            try (PrintWriter out = writer(path)) {
                out.println("{\"type\":\"FeatureCollection\",\"features\":[");
                for (int i = 0; i < result.areas.size(); i++) {
                    AreaObject a = result.areas.get(i);
                    if (i > 0) {
                        out.println(",");
                    }
                    out.print("{\"type\":\"Feature\",\"properties\":{");
                    out.print("\"id\":\"" + esc(a.id) + "\",\"name\":\"" + esc(a.name) + "\",\"weight\":" + areaWeight.getOrDefault(a.id, 0L));
                    out.print("},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[");
                    Coordinate[] cs = a.geometry.getExteriorRing().getCoordinates();
                    for (int j = 0; j < cs.length; j++) {
                        if (j > 0) {
                            out.print(",");
                        }
                        out.printf(Locale.US, "[%.8f,%.8f]", unprojectLon(cs[j].x, cs[j].y), unprojectLat(cs[j].y));
                    }
                    out.print("]]}}");
                }
                out.println("]}");
            }
        }

        static void writeTrees(Path path, List<RouteLine> routes) throws IOException {
            try (PrintWriter out = writer(path)) {
                out.println("{\"type\":\"FeatureCollection\",\"features\":[");
                for (int i = 0; i < routes.size(); i++) {
                    RouteLine route = routes.get(i);
                    if (i > 0) {
                        out.println(",");
                    }
                    out.print("{\"type\":\"Feature\",\"properties\":{");
                    out.print("\"mode\":\"" + esc(route.mode) + "\",\"house_id\":" + route.houseId
                            + ",\"entry_id\":\"" + esc(route.entryId) + "\",\"entry_weight\":" + route.entryWeight);
                    out.print("},\"geometry\":{\"type\":\"LineString\",\"coordinates\":[");
                    for (int j = 0; j < route.nodes.size(); j++) {
                        GraphNode n = route.nodes.get(j);
                        if (j > 0) {
                            out.print(",");
                        }
                        out.printf(Locale.US, "[%.8f,%.8f]", unprojectLon(n.x, n.y), unprojectLat(n.y));
                    }
                    out.print("]}}");
                }
                out.println("]}");
            }
        }

        static PrintWriter writer(Path path) throws IOException {
            return new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8));
        }
    }

    static final class ParcelExtractor {
        static void run(Config config) throws IOException {
            Files.createDirectories(config.importedDir);
            List<String> requested = Files.readAllLines(config.lebyazhyeParcelListPath, StandardCharsets.UTF_8)
                    .stream().map(String::trim).filter(s -> !s.isEmpty()).distinct().collect(Collectors.toList());
            Path searchDir = config.importedDir.resolve("nspd-lebyazhye-search");
            List<String> geoJsonFeatures = new ArrayList<>();
            List<String> reportRows = new ArrayList<>();
            reportRows.add("parcel,status,features,areaSqm,permittedUse,category,ownership,address,source");

            for (String parcel : requested) {
                Path response = searchDir.resolve(parcel.replace(':', '-') + ".json");
                if (!Files.exists(response)) {
                    reportRows.add(csv(parcel, "no_response", "0", "", "", "", "", "", response.toString()));
                    continue;
                }
                JsonNode root = JSON.readTree(response.toFile());
                JsonNode features = root.path("data").path("features");
                int featureCount = features.isArray() ? features.size() : 0;
                boolean exact = false;
                for (JsonNode feature : features) {
                    JsonNode props = feature.path("properties");
                    JsonNode opts = props.path("options");
                    String cad = firstNonBlank(opts.path("cad_num").asText(""), props.path("descr").asText(""),
                            props.path("label").asText(""));
                    if (!parcel.equals(cad)) {
                        continue;
                    }
                    exact = true;
                    String geometry = geometry3857ToLonLatJson(feature.path("geometry"));
                    String permittedUse = text(opts.path("permitted_use_established_by_document"));
                    String category = text(opts.path("land_record_category_type"));
                    String ownership = text(opts.path("ownership_type"));
                    String area = firstNonBlank(opts.path("land_record_area_verified").asText(""),
                            opts.path("specified_area").asText(""));
                    String address = text(opts.path("readable_address"));
                    String status = geometry == null ? "found_no_geometry" : "found_with_geometry";
                    reportRows.add(csv(parcel, status, Integer.toString(featureCount), area, permittedUse,
                            category, ownership, address, response.toString()));
                    if (geometry != null) {
                        geoJsonFeatures.add("{\"type\":\"Feature\",\"properties\":{\"cadastral\":\"" + esc(parcel)
                                + "\",\"permittedUse\":\"" + esc(permittedUse)
                                + "\",\"category\":\"" + esc(category)
                                + "\",\"ownership\":\"" + esc(ownership)
                                + "\",\"areaSqm\":\"" + esc(area)
                                + "\",\"source\":\"NSPD geoportal cached 2026-08-29\"},\"geometry\":" + geometry + "}");
                    }
                }
                if (!exact) {
                    reportRows.add(csv(parcel, "not_found_exact", Integer.toString(featureCount), "", "", "", "",
                            "", response.toString()));
                }
            }

            Path geoJson = config.importedDir.resolve("lebyazhye-oopt-user-parcels.geojson");
            Files.writeString(geoJson, "{\"type\":\"FeatureCollection\",\"features\":[\n"
                    + String.join(",\n", geoJsonFeatures) + "\n]}\n", StandardCharsets.UTF_8);
            Path report = config.importedDir.resolve("lebyazhye-parcel-fetch-report.csv");
            Files.write(report, reportRows, StandardCharsets.UTF_8);

            List<ParcelCandidate> candidates = scanParcelCandidates(config);
            writeHypothesisReport(config.importedDir.resolve("lebyazhye-oopt-hypotheses.md"), requested, candidates);
            System.out.println("Generated " + geoJson.toAbsolutePath() + " features=" + geoJsonFeatures.size());
            System.out.println("Generated " + report.toAbsolutePath());
            System.out.println("Generated " + config.importedDir.resolve("lebyazhye-oopt-hypotheses.md").toAbsolutePath());
        }

        static List<ParcelCandidate> scanParcelCandidates(Config config) throws IOException {
            Map<String, ParcelCandidate> byCad = new HashMap<>();
            List<Path> paths = new ArrayList<>();
            paths.add(config.importedDir.resolve("kazan-parking-etl-http/cache.json"));
            Path searchDir = config.importedDir.resolve("nspd-lebyazhye-search");
            if (Files.isDirectory(searchDir)) {
                try (var stream = Files.list(searchDir)) {
                    stream.filter(p -> p.toString().endsWith(".json")).forEach(paths::add);
                }
            }
            for (Path path : paths) {
                if (!Files.exists(path)) {
                    continue;
                }
                JsonNode root = JSON.readTree(path.toFile());
                List<JsonNode> responses = new ArrayList<>();
                if (root.has("data")) {
                    responses.add(root.path("data"));
                } else {
                    root.fields().forEachRemaining(e -> {
                        try {
                            responses.add(JSON.readTree(e.getValue().asText()));
                        } catch (IOException ignored) {
                            // Cache has mixed response types; only JSON FeatureCollections are relevant here.
                        }
                    });
                }
                for (JsonNode response : responses) {
                    try {
                        for (JsonNode feature : response.path("features")) {
                            JsonNode props = feature.path("properties");
                            JsonNode opts = props.path("options");
                            String cad = firstNonBlank(opts.path("cad_num").asText(""), props.path("descr").asText(""));
                            if (cad.isEmpty()) {
                                continue;
                            }
                            String permittedUse = text(opts.path("permitted_use_established_by_document"));
                            String category = text(opts.path("land_record_category_type"));
                            String address = text(opts.path("readable_address"));
                            String haystack = (permittedUse + " " + category + " " + address).toLowerCase(Locale.ROOT);
                            if (haystack.contains("охрана природ") || haystack.contains("особо охраня")
                                    || haystack.contains("лесопарк") || haystack.contains("лебяж")
                                    || haystack.contains("водные объекты")) {
                                byCad.putIfAbsent(cad, new ParcelCandidate(cad, permittedUse, category, address));
                            }
                        }
                    } catch (RuntimeException ignored) {
                        // Skip malformed cached entries.
                    }
                }
            }
            return byCad.values().stream().sorted(Comparator.comparing(c -> c.cadastral)).collect(Collectors.toList());
        }

        static void writeHypothesisReport(Path path, List<String> requested, List<ParcelCandidate> candidates) throws IOException {
            List<String> lines = new ArrayList<>();
            lines.add("# Lebyazhye OOPT cadastral hypotheses");
            lines.add("");
            lines.add("## Strict parcel list used for Lebyazhye mode");
            requested.forEach(p -> lines.add("- `" + p + "`"));
            lines.add("");
            lines.add("## Hypothesis A: explicit Lebyazhye/OOPT permitted use");
            candidates.stream().filter(c -> containsAny(c.permittedUse, "лебяж", "особо охраня", "лесопарк"))
                    .forEach(c -> lines.add("- `" + c.cadastral + "` - " + c.permittedUse));
            lines.add("");
            lines.add("## Hypothesis B: nature protection permitted use");
            candidates.stream().filter(c -> containsAny(c.permittedUse, "охрана природ"))
                    .forEach(c -> lines.add("- `" + c.cadastral + "` - " + c.permittedUse));
            lines.add("");
            lines.add("## Hypothesis C: water objects plus nature context");
            candidates.stream().filter(c -> containsAny(c.permittedUse, "водные объекты"))
                    .forEach(c -> lines.add("- `" + c.cadastral + "` - " + c.permittedUse));
            lines.add("");
            lines.add("## Hypothesis D: Lebyazhye mentioned in address/context");
            candidates.stream().filter(c -> containsAny(c.address, "лебяж"))
                    .forEach(c -> lines.add("- `" + c.cadastral + "` - " + c.address));
            Files.write(path, lines, StandardCharsets.UTF_8);
        }

        static boolean containsAny(String value, String... needles) {
            String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
            return Arrays.stream(needles).anyMatch(lower::contains);
        }

        static String geometry3857ToLonLatJson(JsonNode geometry) {
            String type = geometry.path("type").asText("");
            if ("Polygon".equals(type)) {
                return "{\"type\":\"Polygon\",\"coordinates\":" + polygon3857ToLonLatJson(geometry.path("coordinates")) + "}";
            }
            if ("MultiPolygon".equals(type)) {
                List<String> polygons = new ArrayList<>();
                for (JsonNode polygon : geometry.path("coordinates")) {
                    polygons.add(polygon3857ToLonLatJson(polygon));
                }
                return "{\"type\":\"MultiPolygon\",\"coordinates\":[" + String.join(",", polygons) + "]}";
            }
            return null;
        }

        static String polygon3857ToLonLatJson(JsonNode polygon) {
            List<String> rings = new ArrayList<>();
            for (JsonNode ring : polygon) {
                List<String> points = new ArrayList<>();
                for (JsonNode point : ring) {
                    double lon = unprojectLon(point.get(0).asDouble(), point.get(1).asDouble());
                    double lat = unprojectLat(point.get(1).asDouble());
                    points.add(String.format(Locale.US, "[%.8f,%.8f]", lon, lat));
                }
                rings.add("[" + String.join(",", points) + "]");
            }
            return "[" + String.join(",", rings) + "]";
        }

        static String csv(String... values) {
            return Arrays.stream(values).map(App::quote).collect(Collectors.joining(","));
        }

        static String text(JsonNode node) {
            return fixMojibake(node.asText(""));
        }

        static String fixMojibake(String value) {
            if (value == null || !(value.contains("Рѕ") || value.contains("Р°") || value.contains("Рµ")
                    || value.contains("СЃ") || value.contains("С…") || value.contains("С‚"))) {
                return Objects.toString(value, "");
            }
            try {
                return new String(value.getBytes(Charset.forName("windows-1251")), StandardCharsets.UTF_8);
            } catch (RuntimeException ex) {
                return value;
            }
        }
    }

    static final class Renderer {
        static void render(Path path, AnalysisResult result, int width, int height) throws IOException {
            Bounds b = Bounds.from(result, width, height);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new Color(245, 247, 241));
            g.fillRect(0, 0, width, height);

            long maxWeight = Math.max(1, result.entries.stream().mapToLong(e -> e.weight).max().orElse(1));
            Map<String, Long> areaWeight = new HashMap<>();
            Map<String, List<Entry>> entriesByArea = new HashMap<>();
            for (Entry e : result.entries) {
                for (String areaId : e.areaIds) {
                    areaWeight.merge(areaId, e.weight, Long::sum);
                    entriesByArea.computeIfAbsent(areaId, k -> new ArrayList<>()).add(e);
                }
            }
            if ("lebyazhye".equals(result.mode)) {
                Area lebyazhyeMask = areaMask(result.areas, b, width, height);
                g.setColor(new Color(188, 211, 158, 128));
                g.fill(lebyazhyeMask);
                drawContinuousGreenGradient(g, result, b, width, height, maxWeight);
                g.setColor(new Color(27, 91, 43, 210));
                g.setStroke(new BasicStroke(2.0f));
                g.draw(lebyazhyeMask);
            } else {
                long maxAreaWeight = Math.max(1, areaWeight.values().stream().mapToLong(Long::longValue).max().orElse(1));
                for (AreaObject area : result.areas) {
                    double k = areaWeight.getOrDefault(area.id, 0L) / (double) maxAreaWeight;
                    g.setColor(new Color(120 - (int) (50 * k), 172 + (int) (60 * k), 113 - (int) (55 * k), 150));
                    Path2D p = path(area.geometry.getExteriorRing().getCoordinates(), b, width, height);
                    g.fill(p);
                    g.setColor(new Color(40, 94, 53, 190));
                    g.setStroke(new BasicStroke(1.2f));
                    g.draw(p);
                }
                drawLocalGreenGradient(g, result, entriesByArea, b, width, height, maxWeight);
            }

            for (RouteLine route : result.routes) {
                double k = Math.min(1, route.entryWeight / (double) maxWeight);
                g.setColor(new Color(20, 80 + (int) (110 * k), 255, 35 + (int) (120 * k)));
                g.setStroke(new BasicStroke((float) (0.4 + 2.4 * k), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                for (int i = 1; i < route.nodes.size(); i++) {
                    GraphNode a = route.nodes.get(i - 1);
                    GraphNode c = route.nodes.get(i);
                    g.drawLine(b.sx(a.x, width), b.sy(a.y, height), b.sx(c.x, width), b.sy(c.y, height));
                }
            }

            for (Entry entry : result.entries) {
                double k = Math.min(1, entry.weight / (double) maxWeight);
                int r = 3 + (int) Math.round(8 * k);
                int x = b.sx(entry.x, width);
                int y = b.sy(entry.y, height);
                g.setColor(new Color(20, 110 + (int) (90 * k), 20, 210));
                g.fillOval(x - r, y - r, r * 2, r * 2);
                g.setColor(new Color(0, 60, 0, 180));
                g.drawOval(x - r, y - r, r * 2, r * 2);
            }

            drawEntryLabels(g, result.entries, b, width, height, maxWeight);

            g.setColor(new Color(30, 30, 30, 220));
            g.drawString(result.mode + " | entries=" + result.entries.size() + " houses=" + result.assignments.size(), 20, 28);
            g.dispose();
            ImageIO.write(image, "png", path.toFile());
        }

        static Path2D path(Coordinate[] cs, Bounds b, int w, int h) {
            Path2D p = new Path2D.Double();
            for (int i = 0; i < cs.length; i++) {
                int x = b.sx(cs[i].x, w);
                int y = b.sy(cs[i].y, h);
                if (i == 0) {
                    p.moveTo(x, y);
                } else {
                    p.lineTo(x, y);
                }
            }
            p.closePath();
            return p;
        }

        static Area areaMask(List<AreaObject> areas, Bounds b, int w, int h) {
            Area mask = new Area();
            for (AreaObject area : areas) {
                mask.add(new Area(path(area.geometry.getExteriorRing().getCoordinates(), b, w, h)));
            }
            return mask;
        }

        static void drawLocalGreenGradient(Graphics2D g, AnalysisResult result, Map<String, List<Entry>> entriesByArea,
                                           Bounds b, int width, int height, long maxWeight) {
            Paint oldPaint = g.getPaint();
            Shape oldClip = g.getClip();
            int heatRadius = Math.max(28, Math.min(width, height) / 34);
            for (AreaObject area : result.areas) {
                Path2D p = path(area.geometry.getExteriorRing().getCoordinates(), b, width, height);
                g.setClip(p);
                for (Entry entry : entriesByArea.getOrDefault(area.id, List.of())) {
                    if (entry.weight <= 0) {
                        continue;
                    }
                    double k = Math.min(1, entry.weight / (double) maxWeight);
                    int x = b.sx(entry.x, width);
                    int y = b.sy(entry.y, height);
                    Color hot = new Color(9, 146 + (int) (88 * k), 35, 80 + (int) (130 * k));
                    Color transparent = new Color(9, 146, 35, 0);
                    g.setPaint(new RadialGradientPaint(new Point2D.Double(x, y), (float) (heatRadius * (0.55 + k)),
                            new float[]{0f, 1f}, new Color[]{hot, transparent}));
                    g.fillOval(x - heatRadius, y - heatRadius, heatRadius * 2, heatRadius * 2);
                }
            }
            g.setClip(oldClip);
            g.setPaint(oldPaint);
        }

        static void drawContinuousGreenGradient(Graphics2D g, AnalysisResult result, Bounds b,
                                                int width, int height, long maxWeight) {
            if (result.entries.isEmpty()) {
                return;
            }
            Shape oldClip = g.getClip();
            g.setClip(areaMask(result.areas, b, width, height));

            int step = Math.max(4, Math.min(width, height) / 1200);
            double influenceMeters = Math.max(b.metersPerPixel(width, height) * step * 45, 900);
            double[][] heat = new double[(height + step - 1) / step][(width + step - 1) / step];
            double maxHeat = 0;
            for (int gy = 0; gy < heat.length; gy++) {
                int y = Math.min(height - 1, gy * step + step / 2);
                double wy = b.yAt(y, height);
                for (int gx = 0; gx < heat[gy].length; gx++) {
                    int x = Math.min(width - 1, gx * step + step / 2);
                    double wx = b.xAt(x, width);
                    double value = 0;
                    for (Entry entry : result.entries) {
                        if (entry.weight <= 0) {
                            continue;
                        }
                        double distance = Math.hypot(wx - entry.x, wy - entry.y);
                        double normalizedWeight = entry.weight / (double) maxWeight;
                        value += normalizedWeight / Math.pow(1.0 + distance / influenceMeters, 1.8);
                    }
                    heat[gy][gx] = value;
                    maxHeat = Math.max(maxHeat, value);
                }
            }
            maxHeat = Math.max(maxHeat, 0.000001);
            for (int gy = 0; gy < heat.length; gy++) {
                for (int gx = 0; gx < heat[gy].length; gx++) {
                    double raw = Math.min(1, heat[gy][gx] / maxHeat);
                    double k = Math.sqrt(raw);
                    int red = 184 - (int) Math.round(154 * k);
                    int green = 218 - (int) Math.round(43 * k);
                    int blue = 134 - (int) Math.round(111 * k);
                    int alpha = 82 + (int) Math.round(168 * k);
                    g.setColor(new Color(Math.max(0, red), Math.max(0, green), Math.max(0, blue), alpha));
                    g.fillRect(gx * step, gy * step, step + 1, step + 1);
                }
            }
            g.setClip(oldClip);
        }

        static void drawEntryLabels(Graphics2D g, List<Entry> entries, Bounds b, int width, int height, long maxWeight) {
            Font oldFont = g.getFont();
            Stroke oldStroke = g.getStroke();
            int fontSize = Math.max(24, Math.min(width, height) / 210);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, fontSize));
            FontMetrics fm = g.getFontMetrics();
            for (Entry entry : entries) {
                if (entry.weight <= 0) {
                    continue;
                }
                double k = Math.min(1, entry.weight / (double) maxWeight);
                String label = Long.toString(entry.weight);
                int x = b.sx(entry.x, width);
                int y = b.sy(entry.y, height);
                int textW = fm.stringWidth(label);
                int tx = x - textW / 2;
                int ty = y - 14 - (int) Math.round(10 * k);
                int padX = 7;
                int padY = 4;
                int boxX = tx - padX;
                int boxY = ty - fm.getAscent() - padY + 2;
                int boxW = textW + padX * 2;
                int boxH = fm.getAscent() + fm.getDescent() + padY * 2;
                g.setColor(new Color(255, 255, 238, 218));
                g.fillRoundRect(boxX, boxY, boxW, boxH, 6, 6);
                g.setColor(new Color(20, 72, 29, 210));
                g.setStroke(new BasicStroke(1.4f));
                g.drawRoundRect(boxX, boxY, boxW, boxH, 6, 6);
                g.setColor(new Color(0, 46, 15, 245));
                g.drawString(label, tx, ty);
            }
            g.setStroke(oldStroke);
            g.setFont(oldFont);
        }
    }

    static final class SpatialIndex<T> {
        final double cell;
        final Map<Long, List<SpatialItem<T>>> cells = new HashMap<>();

        SpatialIndex(double cell) {
            this.cell = cell;
        }

        void add(double x, double y, T value) {
            cells.computeIfAbsent(key(ix(x), iy(y)), k -> new ArrayList<>()).add(new SpatialItem<>(x, y, value));
        }

        SpatialHit<T> nearest(double x, double y, double maxDistance) {
            int radius = Math.max(1, (int) Math.ceil(maxDistance / cell));
            int cx = ix(x);
            int cy = iy(y);
            double best = maxDistance;
            T bestValue = null;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dy = -radius; dy <= radius; dy++) {
                    List<SpatialItem<T>> bucket = cells.get(key(cx + dx, cy + dy));
                    if (bucket == null) {
                        continue;
                    }
                    for (SpatialItem<T> item : bucket) {
                        double distance = Math.hypot(x - item.x, y - item.y);
                        if (distance < best) {
                            best = distance;
                            bestValue = item.value;
                        }
                    }
                }
            }
            return bestValue == null ? null : new SpatialHit<>(bestValue, best);
        }

        int ix(double x) {
            return (int) Math.floor(x / cell);
        }

        int iy(double y) {
            return (int) Math.floor(y / cell);
        }

        long key(int x, int y) {
            return (((long) x) << 32) ^ (y & 0xffffffffL);
        }
    }

    static final class Bounds {
        final double minX;
        final double maxX;
        final double minY;
        final double maxY;

        Bounds(double minX, double maxX, double minY, double maxY) {
            this.minX = minX;
            this.maxX = maxX;
            this.minY = minY;
            this.maxY = maxY;
        }

        static Bounds from(AnalysisResult result, int width, int height) {
            Envelope env = new Envelope();
            for (AreaObject area : result.areas) {
                env.expandToInclude(area.geometry.getEnvelopeInternal());
            }
            for (RouteLine route : result.routes) {
                for (GraphNode node : route.nodes) {
                    env.expandToInclude(node.x, node.y);
                }
            }
            if (env.isNull()) {
                env.expandToInclude(projectLon(49.12), projectLat(55.79));
                env.expandBy(5000);
            }
            env.expandBy(Math.max(env.getWidth(), env.getHeight()) * 0.06);
            double desired = width / (double) height;
            double actual = env.getWidth() / Math.max(1, env.getHeight());
            if (actual > desired) {
                double targetHeight = env.getWidth() / desired;
                env.expandBy(0, (targetHeight - env.getHeight()) / 2);
            } else {
                double targetWidth = env.getHeight() * desired;
                env.expandBy((targetWidth - env.getWidth()) / 2, 0);
            }
            return new Bounds(env.getMinX(), env.getMaxX(), env.getMinY(), env.getMaxY());
        }

        int sx(double x, int width) {
            return (int) Math.round((x - minX) / Math.max(1, maxX - minX) * (width - 1));
        }

        int sy(double y, int height) {
            return (int) Math.round((maxY - y) / Math.max(1, maxY - minY) * (height - 1));
        }

        double xAt(int sx, int width) {
            return minX + sx / (double) Math.max(1, width - 1) * (maxX - minX);
        }

        double yAt(int sy, int height) {
            return maxY - sy / (double) Math.max(1, height - 1) * (maxY - minY);
        }

        double metersPerPixel(int width, int height) {
            return Math.max((maxX - minX) / Math.max(1, width - 1), (maxY - minY) / Math.max(1, height - 1));
        }
    }

    static boolean isWalkable(Map<String, String> tags) {
        String highway = tagValue(tags, "highway");
        if (highway.isEmpty()) {
            return false;
        }
        if ("no".equals(tagValue(tags, "access")) || "no".equals(tagValue(tags, "foot"))) {
            return false;
        }
        if (Set.of("motorway", "motorway_link", "trunk", "trunk_link", "construction", "proposed",
                "raceway", "bus_guideway", "escape").contains(highway)) {
            return false;
        }
        return Set.of("footway", "path", "pedestrian", "steps", "corridor", "living_street", "residential",
                "service", "services", "unclassified", "track", "cycleway", "road", "tertiary",
                "tertiary_link", "secondary", "secondary_link", "primary", "primary_link").contains(highway);
    }

    static boolean isForestOrPark(Map<String, String> tags) {
        String leisure = tagValue(tags, "leisure");
        String landuse = tagValue(tags, "landuse");
        String natural = tagValue(tags, "natural");
        String boundary = tagValue(tags, "boundary");
        return Set.of("park", "garden", "nature_reserve", "recreation_ground").contains(leisure)
                || Set.of("forest", "recreation_ground", "grass", "meadow").contains(landuse)
                || Set.of("wood", "scrub", "heath").contains(natural)
                || "protected_area".equals(boundary)
                || tags.containsKey("protect_class");
    }

    static boolean isProtectedArea(Map<String, String> tags) {
        String leisure = tagValue(tags, "leisure");
        String boundary = tagValue(tags, "boundary");
        return "protected_area".equals(boundary)
                || "nature_reserve".equals(leisure)
                || tags.containsKey("protect_class")
                || tagValue(tags, "protection_title").toLowerCase(Locale.ROOT).contains("protected")
                || tagValue(tags, "protection_title").contains("природ");
    }

    static boolean isLebyazhyeArea(AreaObject area) {
        String haystack = (area.name + " " + area.tags).toLowerCase(Locale.ROOT);
        return haystack.contains("лебяж") || haystack.contains("lebyazh") || haystack.contains("lebyaz");
    }

    static Polygon polygonFromLonLat(List<LonLat> lonLat) {
        if (lonLat == null || lonLat.size() < 4) {
            return null;
        }
        List<Coordinate> cs = new ArrayList<>();
        for (LonLat ll : lonLat) {
            cs.add(new Coordinate(projectLon(ll.lon), projectLat(ll.lat)));
        }
        Coordinate first = cs.get(0);
        Coordinate last = cs.get(cs.size() - 1);
        if (first.distance(last) > 0.001) {
            cs.add(new Coordinate(first));
        }
        if (cs.size() < 4) {
            return null;
        }
        try {
            LinearRing ring = GEOMETRY.createLinearRing(cs.toArray(Coordinate[]::new));
            Polygon polygon = GEOMETRY.createPolygon(ring);
            if (!polygon.isValid()) {
                Geometry fixed = polygon.buffer(0);
                if (fixed instanceof Polygon) {
                    return (Polygon) fixed;
                }
                return null;
            }
            return polygon;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static Map<String, String> readTags(JsonNode tagsNode) {
        Map<String, String> tags = new HashMap<>();
        if (tagsNode != null && tagsNode.isObject()) {
            tagsNode.fields().forEachRemaining(e -> tags.put(e.getKey(), e.getValue().asText("")));
        }
        return tags;
    }

    static List<LonLat> readGeometry(JsonNode geometry) {
        List<LonLat> result = new ArrayList<>();
        if (geometry != null && geometry.isArray()) {
            for (JsonNode p : geometry) {
                if (p.has("lon") && p.has("lat")) {
                    result.add(new LonLat(p.path("lon").asDouble(), p.path("lat").asDouble()));
                }
            }
        }
        return result;
    }

    static String tag(OsmElement e, String key) {
        return tagValue(e.tags, key);
    }

    static String tagValue(Map<String, String> tags, String key) {
        return tags == null ? "" : tags.getOrDefault(key, "").toLowerCase(Locale.ROOT);
    }

    static int firstPositive(int... values) {
        for (int v : values) {
            if (v > 0) {
                return v;
            }
        }
        return 0;
    }

    static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    static int parseFirstInt(String value) {
        if (value == null) {
            return 0;
        }
        Matcher m = Pattern.compile("\\d+").matcher(value);
        return m.find() ? Integer.parseInt(m.group()) : 0;
    }

    static double projectLon(double lon) {
        return Math.toRadians(lon) * EARTH_RADIUS;
    }

    static double projectLat(double lat) {
        return Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2)) * EARTH_RADIUS;
    }

    static double unprojectLon(double x, double ignoredY) {
        return Math.toDegrees(x / EARTH_RADIUS);
    }

    static double unprojectLat(double y) {
        return Math.toDegrees(2 * Math.atan(Math.exp(y / EARTH_RADIUS)) - Math.PI / 2);
    }

    static String quote(String value) {
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    static String esc(String value) {
        return Objects.toString(value, "").replace("\\", "\\\\").replace("\"", "\\\"");
    }

    enum AreaMode {
        ALL,
        LEBYAZHYE
    }

    enum EntryStrategy {
        SAMPLED_BOUNDARY("sampled boundary"),
        BOUNDARY_CROSSINGS("walkable graph / OOPT boundary crossings");

        final String label;

        EntryStrategy(String label) {
            this.label = label;
        }
    }

    static final class LonLat {
        final double lon;
        final double lat;

        LonLat(double lon, double lat) {
            this.lon = lon;
            this.lat = lat;
        }
    }

    static final class OsmElement {
        final String type;
        final long id;
        final Map<String, String> tags;
        final List<LonLat> lonLat;

        OsmElement(String type, long id, Map<String, String> tags, List<LonLat> lonLat) {
            this.type = type;
            this.id = id;
            this.tags = tags;
            this.lonLat = lonLat;
        }
    }

    static final class House {
        final long id;
        final double x;
        final double y;
        final double lon;
        final double lat;
        final int flats;
        final String buildingType;

        House(long id, double x, double y, double lon, double lat, int flats, String buildingType) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.lon = lon;
            this.lat = lat;
            this.flats = flats;
            this.buildingType = buildingType;
        }
    }

    static final class AreaObject {
        final String id;
        final String name;
        final Map<String, String> tags;
        final Polygon geometry;

        AreaObject(String id, String name, Map<String, String> tags, Polygon geometry) {
            this.id = id;
            this.name = name;
            this.tags = tags;
            this.geometry = geometry;
        }
    }

    static final class Entry {
        final String id;
        final int graphNodeId;
        final List<String> areaIds = new ArrayList<>();
        final double x;
        final double y;
        final double lon;
        final double lat;
        long weight;
        int houseCount;

        Entry(String id, int graphNodeId, String areaId, double x, double y, double lon, double lat) {
            this.id = id;
            this.graphNodeId = graphNodeId;
            this.areaIds.add(areaId);
            this.x = x;
            this.y = y;
            this.lon = lon;
            this.lat = lat;
        }
    }

    static final class Assignment {
        final String mode;
        final House house;
        final Entry entry;
        final int graphNodeId;
        final double distanceMeters;

        Assignment(String mode, House house, Entry entry, int graphNodeId, double distanceMeters) {
            this.mode = mode;
            this.house = house;
            this.entry = entry;
            this.graphNodeId = graphNodeId;
            this.distanceMeters = distanceMeters;
        }
    }

    static final class RouteLine {
        final String mode;
        final long houseId;
        final String entryId;
        final long entryWeight;
        final List<GraphNode> nodes;

        RouteLine(String mode, long houseId, String entryId, long entryWeight, List<GraphNode> nodes) {
            this.mode = mode;
            this.houseId = houseId;
            this.entryId = entryId;
            this.entryWeight = entryWeight;
            this.nodes = nodes;
        }
    }

    static final class GraphNode {
        final int id;
        final double x;
        final double y;
        final List<GraphEdge> edges;

        GraphNode(int id, double x, double y, List<GraphEdge> edges) {
            this.id = id;
            this.x = x;
            this.y = y;
            this.edges = edges;
        }
    }

    static final class GraphEdge {
        final int to;
        final double distance;

        GraphEdge(int to, double distance) {
            this.to = to;
            this.distance = distance;
        }
    }

    static final class State {
        final int nodeId;
        final double distance;

        State(int nodeId, double distance) {
            this.nodeId = nodeId;
            this.distance = distance;
        }
    }

    static final class Nearest {
        final int nodeId;
        final double distance;

        Nearest(int nodeId, double distance) {
            this.nodeId = nodeId;
            this.distance = distance;
        }
    }

    static final class RoutingResult {
        final double[] distance;
        final int[] parent;
        final String[] sourceEntryId;

        RoutingResult(double[] distance, int[] parent, String[] sourceEntryId) {
            this.distance = distance;
            this.parent = parent;
            this.sourceEntryId = sourceEntryId;
        }
    }

    static final class AnalysisResult {
        final String mode;
        final List<Entry> entries;
        final List<Assignment> assignments;
        final List<RouteLine> routes;
        final List<AreaObject> areas;

        AnalysisResult(String mode, List<Entry> entries, List<Assignment> assignments, List<RouteLine> routes,
                       List<AreaObject> areas) {
            this.mode = mode;
            this.entries = entries;
            this.assignments = assignments;
            this.routes = routes;
            this.areas = areas;
        }
    }

    static final class SpatialItem<T> {
        final double x;
        final double y;
        final T value;

        SpatialItem(double x, double y, T value) {
            this.x = x;
            this.y = y;
            this.value = value;
        }
    }

    static final class SpatialHit<T> {
        final T value;
        final double distance;

        SpatialHit(T value, double distance) {
            this.value = value;
            this.distance = distance;
        }
    }

    static final class ParcelCandidate {
        final String cadastral;
        final String permittedUse;
        final String category;
        final String address;

        ParcelCandidate(String cadastral, String permittedUse, String category, String address) {
            this.cadastral = cadastral;
            this.permittedUse = permittedUse;
            this.category = category;
            this.address = address;
        }
    }

    static final class Config {
        final Path osmPath;
        final Path apartmentHintsPath;
        final Path importedDir;
        final Path outputDir;
        final Path logDir;
        final Path lebyazhyeGeoJson;
        final Path lebyazhyeOsmPath;
        final Path lebyazhyeParcelListPath;
        final boolean extractLebyazhyeParcels;
        final int limitHouses;
        final double maxDistanceMeters;
        final double sampleStepMeters;
        final double lebyazhyeSampleStepMeters;
        final double snapDistanceMeters;
        final int imageWidth;
        final int imageHeight;

        Config(Path osmPath, Path apartmentHintsPath, Path importedDir, Path outputDir, Path logDir,
               Path lebyazhyeGeoJson, Path lebyazhyeOsmPath, Path lebyazhyeParcelListPath,
               boolean extractLebyazhyeParcels, int limitHouses, double maxDistanceMeters, double sampleStepMeters,
               double lebyazhyeSampleStepMeters, double snapDistanceMeters,
               int imageWidth, int imageHeight) {
            this.osmPath = osmPath;
            this.apartmentHintsPath = apartmentHintsPath;
            this.importedDir = importedDir;
            this.outputDir = outputDir;
            this.logDir = logDir;
            this.lebyazhyeGeoJson = lebyazhyeGeoJson;
            this.lebyazhyeOsmPath = lebyazhyeOsmPath;
            this.lebyazhyeParcelListPath = lebyazhyeParcelListPath;
            this.extractLebyazhyeParcels = extractLebyazhyeParcels;
            this.limitHouses = limitHouses;
            this.maxDistanceMeters = maxDistanceMeters;
            this.sampleStepMeters = sampleStepMeters;
            this.lebyazhyeSampleStepMeters = lebyazhyeSampleStepMeters;
            this.snapDistanceMeters = snapDistanceMeters;
            this.imageWidth = imageWidth;
            this.imageHeight = imageHeight;
        }

        static Config parse(String[] args) {
            Map<String, String> a = new HashMap<>();
            for (int i = 0; i < args.length; i++) {
                if (args[i].startsWith("--")) {
                    String key = args[i];
                    String value = i + 1 < args.length && !args[i + 1].startsWith("--") ? args[++i] : "true";
                    a.put(key, value);
                }
            }
            return new Config(
                    Path.of(a.getOrDefault("--osm", "data/imported/osmsidewalk/overpass-full.json")),
                    Path.of(a.getOrDefault("--apartments", "data/imported/osmsidewalk/apartments.json")),
                    Path.of(a.getOrDefault("--imported", "data/imported")),
                    Path.of(a.getOrDefault("--out", "data/output")),
                    Path.of(a.getOrDefault("--logs", "logs")),
                    a.containsKey("--lebyazhye-geojson") ? Path.of(a.get("--lebyazhye-geojson")) : null,
                    Path.of(a.getOrDefault("--lebyazhye-osm", "data/imported/lebyazhye-overpass-boundaries.json")),
                    Path.of(a.getOrDefault("--lebyazhye-parcels", "data/imported/lebyazhye-parcels-user-list.txt")),
                    Boolean.parseBoolean(a.getOrDefault("--extract-lebyazhye-parcels", "false")),
                    Integer.parseInt(a.getOrDefault("--limit-houses", "0")),
                    Double.parseDouble(a.getOrDefault("--max-distance-m", "5000")),
                    Double.parseDouble(a.getOrDefault("--sample-step-m", "6")),
                    Double.parseDouble(a.getOrDefault("--lebyazhye-sample-step-m", "6")),
                    Double.parseDouble(a.getOrDefault("--snap-distance-m", "180")),
                    Integer.parseInt(a.getOrDefault("--image-width", "8800")),
                    Integer.parseInt(a.getOrDefault("--image-height", "7200"))
            );
        }
    }

    static final class Log implements Closeable {
        final BufferedWriter out;

        Log(Path path) throws IOException {
            this.out = Files.newBufferedWriter(path, StandardCharsets.UTF_8);
        }

        synchronized void stage(String percent, String message) {
            String prefix = percent == null ? "" : "[" + percent + "] ";
            String line = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_TIME) + " " + prefix + message;
            System.out.println(line);
            try {
                out.write(line);
                out.newLine();
                out.flush();
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }
}
