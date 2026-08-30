# Не радиусом единым: считаем пешую доступность городского леса по OSM, кадастру и графу дорог

> Черновик для Habr.
>
> Иллюстрации для вставки:
>
> - `data/output/lebyazhye.png`
> - `data/output/all-forest-park.png`
> - `data/output/lebyazhye-01km.png` ... `data/output/lebyazhye-10km.png`
> - `data/output/razyezd-vosstaniya-to-lebyazhye-entry.geojson`

## Зачем это считать

На городских картах доступность парков часто показывают окружностями: 500 метров, 1 километр, 15 минут пешком. Это удобно для слайда, но плохо описывает реальный город.

Человек не идет по окружности. Он идет по тротуарам, дворам, проездам, переходам, лестницам, дорожкам и тропинкам. Между домом и лесом может быть 400 метров по прямой, но два километра пешком из-за шоссе. Или наоборот: формально зеленая зона рядом, но входов с этой стороны нет, и вся нагрузка ложится на несколько конкретных точек.

Мне хотелось получить не декоративный радиус, а ответы на прикладные вопросы:

- от каких домов реально можно дойти до леса или парка;
- к какому именно входу ведет кратчайший пеший путь;
- какие входы собирают больше всего жителей;
- как меняется зона охвата при 1, 2, 3 ... 10 км пешего расстояния;
- что меняется, если для конкретного объекта брать не OSM-полигон леса, а юридическую границу ООПТ.

В качестве кейса я взял Казань и городской лесопарк Лебяжье. В результате получился Java/Maven-проект `tizkererlekurman`, который работает с локально закешированными геоданными, строит пешеходный граф, считает ближайшие входы в зеленые зоны и рендерит карту нагрузки.

![Строгий режим Лебяжьего: ООПТ, входы, веса и деревья пеших маршрутов](https://raw.githubusercontent.com/Eljah/tizkererlekurman/master/docs/habr-images/lebyazhye.jpg)

<cut/>

## Почему одного OSM-полигона леса недостаточно

Первая очевидная идея: взять из OpenStreetMap все `natural=wood`, `landuse=forest`, `leisure=park`, построить их границы и считать расстояния до них.

Для общего режима "все леса и парки" это нормальный подход. Но для Лебяжьего он быстро ломается.

У городского лесопарка есть юридическая граница ООПТ. Она не обязана совпадать с тем, как в OSM нарисованы лесные полигоны. OSM-лес может быть разрезан дорогами, где-то отсутствовать, где-то включать обычные зеленые фрагменты, которые не входят в ООПТ. Если смешать эти источники, карта будет выглядеть правдоподобно, но отвечать не на тот вопрос.

Поэтому в проекте два режима:

- `all-forest-park`: все найденные в OSM леса, парки, сады, зоны отдыха и protected-area;
- `lebyazhye`: только строгий слой Лебяжьего по кадастровым участкам ООПТ.

Для `lebyazhye` fallback на обычные OSM-зеленые зоны отключен принципиально. Если нет границы ООПТ или кадастрового слоя, лучше явно получить пустой или неполный результат, чем молча подставить похожий лесной полигон.

## Какие данные используются и как они скачиваются

Все входные данные копируются внутрь проекта в `data/imported`. Это было отдельным требованием: расчет не должен зависеть от соседних проектов и их текущего состояния.

Основные источники:

- `data/imported/osmsidewalk/overpass-full.json`: широкий Overpass-экстракт по Казани, откуда берутся дороги, дорожки, здания и зеленые зоны;
- `data/imported/osmsidewalk/buildings.geojson`: кэшированные полигоны зданий;
- `data/imported/osmsidewalk/apartments.json`: подсказки по числу квартир в домах;
- `data/imported/kazan-parking-etl-http/nspd-parcels.json` и связанные файлы: локальный кадастровый кэш;
- `data/imported/zebraanomaly/kazan-osm.json`: дополнительный OSM-контекст по дорогам и переходам;
- `data/imported/lebyazhye-parcels-user-list.txt`: строгий список кадастровых участков для режима Лебяжьего;
- `data/imported/lebyazhye-oopt-user-parcels.geojson`: собранная геометрия этих участков.

Тут есть важная инженерная деталь: `tizkererlekurman` не ходит в сеть во время основного расчета. Он читает уже скопированные файлы. Сетевые клиенты жили в исходных проектах, которые я использовал как поставщиков кэша.

### OSM: Overpass и Nominatim

OSM-слой пришел из `osmsidewalk`. Там использовался `OkHttpClient` и два публичных endpoint'а:

```text
https://nominatim.openstreetmap.org/search
https://overpass-api.de/api/interpreter
```

Nominatim использовался для превращения имени места в bounding box. Запрос шел как `GET`:

```text
/search?q=Казань&format=json&limit=1
```

Ответ сохранялся в файл вида:

```text
osm-cache/nominatim_<normalized-place>.json
```

Overpass запрашивался `POST`-ом. Для широкого дорожного слоя и переходов использовался Overpass QL такого типа:

```ql
[out:json][timeout:900][bbox:55.6575144268,48.7970967460,55.9645030892,49.4204531440];
(
  way["highway"~"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|pedestrian|footway|path|steps|cycleway|track|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)$"];
  node["highway"="crossing"];
  node["crossing"];
  way["highway"="crossing"];
);
out body;
>;
out skel qt;
```

Для квартирности был отдельный Overpass-запрос:

```ql
[out:json][timeout:60];
(
  way["building"]["building:flats"]({{bbox}});
  way["building"]["addr:flats"]({{bbox}});
);
out body tags;
```

Кэширование простое: ключ строится из bbox, ответ кладется как сырой JSON:

```text
osm-cache/overpass_<bbox>.json
osm-cache/apartments_<bbox>.json
osm-cache/buildings_<bbox>.geojson
```

В проект `tizkererlekurman` эти результаты уже скопированы как:

```text
data/imported/osmsidewalk/overpass-full.json
data/imported/osmsidewalk/apartments.json
data/imported/osmsidewalk/buildings.geojson
```

Смысл такого подхода простой: Overpass не дергается при каждом эксперименте с алгоритмом. Можно менять Dijkstra, фильтр дорог, входы, рендер и получать воспроизводимый результат на одном и том же снимке данных.

### Кадастр: NSPD geoportal и WMS

Кадастровые данные пришли из проекта `kazan-parking-etl-http`. Там использовался `OkHttpClient`, общий файловый HTTP-кэш и два режима работы с НСПД:

```text
https://nspd.gov.ru/api/geoportal/v2/search/geoportal
https://nspd.gov.ru/api/aeggis/v4/36048/wms
```

Geoportal search применялся, когда есть кадастровый номер и надо найти карточку/геометрию участка:

```text
GET /api/geoportal/v2/search/geoportal?thematicSearchId=1&query=16:50:000000:30568
Referer: https://nspd.gov.ru/map?thematic=PKK
```

WMS применялся для привязки дома к участку по координате. Сначала клиент прогревал referer-карту, потом делал `GetCapabilities`, находил слой земельных участков и формат ответа, после чего выполнял `GetFeatureInfo` около точки дома в EPSG:3857:

```text
SERVICE=WMS
VERSION=1.3.0
REQUEST=GetFeatureInfo
CRS=EPSG:3857
BBOX=<x-5>,<y-5>,<x+5>,<y+5>
WIDTH=101
HEIGHT=101
I=50
J=50
LAYERS=<detected parcel layer>
QUERY_LAYERS=<detected parcel layer>
INFO_FORMAT=application/json
FEATURE_COUNT=10
```

Если WMS 1.3.0 не отдавал JSON, клиент пробовал вариант WMS 1.1.1 с `SRS`, `X`, `Y`.

Файловый кэш в `kazan-parking-etl-http` устроен как `Map<URL, body>` в `osm-cache/cache.json`. Перед сетевым запросом проверяется полный URL, после ответа JSON атомарно перезаписывается через временный файл:

```java
String url = req.url().toString();
String body = cache.get(url);
if (body != null) {
    return body;
}
try (Response r = http.newCall(req).execute()) {
    body = Objects.requireNonNull(r.body()).string();
    cache.put(url, body);
    Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
    om.writeValue(tmp.toFile(), cache);
    Files.move(tmp, file, REPLACE_EXISTING, ATOMIC_MOVE);
    return body;
}
```

В `tizkererlekurman` попали уже готовые копии:

```text
data/imported/kazan-parking-etl-http/cache.json
data/imported/kazan-parking-etl-http/nspd-parcels.json
data/imported/kazan-parking-etl-http/nspd-parcel-stats.json
```

Для Лебяжьего этого оказалось недостаточно: домовой кадастровый кэш не содержал нужные ООПТ-участки как `parcelCadastral`. Поэтому был сделан отдельный targeted-кэш по списку кадастровых номеров пользователя:

```text
data/imported/nspd-lebyazhye-search/16-50-000000-30568.json
data/imported/nspd-lebyazhye-search/16-50-000000-30564.json
...
```

Из этих ответов собран слой:

```text
data/imported/lebyazhye-oopt-user-parcels.geojson
```

А рядом сохранен отчет по каждому участку:

```text
data/imported/lebyazhye-parcel-fetch-report.csv
```

В основном расчете этот GeoJSON уже считается локальным источником истины для режима `lebyazhye`.

На одном из полных прогонов проект загрузил:

- 233243 OSM-элемента;
- 128869 жилых зданий;
- 54343 walkable ways;
- 224014 узлов графа;
- 251799 ребер графа;
- 4457 полигонов лесов и парков в общем режиме.

Для строгого режима Лебяжьего после сборки кадастровых участков получилось 25 полигонов, 480 точек входа через границу и 8186 назначенных жилых домов в пределах расчетного ограничения.

![Общий режим: все леса и парки из OSM, входы и деревья маршрутов](https://raw.githubusercontent.com/Eljah/tizkererlekurman/master/docs/habr-images/all-forest-park.jpg)

Технически проект специально оставлен без тяжелого GIS-стека. В `pom.xml` всего две прикладные зависимости:

```xml
<dependency>
    <groupId>com.fasterxml.jackson.core</groupId>
    <artifactId>jackson-databind</artifactId>
    <version>2.17.2</version>
</dependency>
<dependency>
    <groupId>org.locationtech.jts</groupId>
    <artifactId>jts-core</artifactId>
    <version>1.20.0</version>
</dependency>
```

Jackson читает Overpass JSON, GeoJSON и кадастровые кэши. JTS нужен для геометрии: полигонов, границ, `covers`, `distance`, `buffer(0)` для починки невалидных колец и `LengthIndexedLine` для сэмплирования границ. Сборка делается Maven Shade Plugin, чтобы получить один запускаемый jar.

## Как извлекаются дома и их вес

Единица нагрузки в проекте не дом, а приблизительное число домохозяйств.

Если известна квартирность, вес дома равен числу квартир. Если дом частный или квартирность неизвестна, используется fallback `1`. Это грубая, но полезная оценка: вход, к которому привязаны три многоквартирных дома, должен быть тяжелее входа, к которому привязаны три индивидуальных дома.

В коде это обычная нормализация тегов OSM и кэша квартирности:

```java
int flats = firstPositive(
        parseFirstInt(tag(e, "building:flats")),
        parseFirstInt(tag(e, "addr:flats")),
        parseFirstInt(tag(e, "flats")),
        hints.getOrDefault(e.id, 0));
if (flats <= 0) {
    flats = 1;
}

Point c = polygon.getCentroid();
result.add(new House(
        e.id,
        c.getX(), c.getY(),
        unprojectLon(c.getX(), c.getY()),
        unprojectLat(c.getY()),
        flats,
        tag(e, "building")));
```

Здесь `c.getX()` и `c.getY()` уже в Web Mercator, а `unprojectLon/Lat` возвращают координаты для CSV и GeoJSON.

В выходном CSV это сохраняется как назначение дома входу:

```text
mode,house_id,house_lon,house_lat,flats,entry_id,entry_lon,entry_lat,distance_m
```

Дальше вес входа считается как сумма `flats` всех домов, для которых этот вход оказался ближайшим по графу.

## Как строится пешеходный граф

Граф строится из OSM-линий, по которым пешеход потенциально может двигаться:

- `footway`, `path`, `pedestrian`, `steps`;
- жилые улицы;
- сервисные и внутриквартальные проезды;
- автомобильные дороги там, где они нужны для связности движения вдоль улицы;
- переходы через проезжие части, включая зебры, подземные и надземные переходы.

Последний пункт оказался важнее, чем кажется. Если брать только идеально размеченные отдельные пешеходные дорожки, город разваливается на острова. Во дворах, поселках и промзонах часто нет отдельного `footway`, но люди ходят по внутриквартальным проездам и обочинам.

Отдельно проверялись пересечения с крупными дорогами. Например, в районе Горьковского шоссе маршруты сначала не переходили трассу, хотя подземные переходы там есть. После диагностики в граф были добавлены недостающие crossing connectors там, где в OSM действительно есть фрагменты переходов.

Фильтр ребер графа выглядит консервативно: явно запрещенные для пешеходов объекты отбрасываются, но сервисные проезды и улицы остаются, потому что в реальном городе они часто являются единственной связностью дворов и поселков.

```java
static boolean isWalkable(Map<String, String> tags) {
    String highway = tagValue(tags, "highway");
    if (highway.isEmpty()) {
        return false;
    }
    if ("no".equals(tagValue(tags, "access")) || "no".equals(tagValue(tags, "foot"))) {
        return false;
    }
    if (Set.of("motorway", "motorway_link", "trunk", "trunk_link",
            "construction", "proposed", "raceway").contains(highway)) {
        return false;
    }
    return Set.of("footway", "path", "pedestrian", "steps", "living_street",
            "residential", "service", "track", "cycleway", "tertiary",
            "secondary", "primary").contains(highway);
}
```

Сам граф собирается из последовательных точек OSM way. Для топологии используются спроецированные координаты, а длина ребра считается отдельно в реальных метрах:

```java
for (OsmElement e : osm.elements) {
    if (!"way".equals(e.type) || e.lonLat.size() < 2 || !isWalkable(e.tags)) {
        continue;
    }
    int previous = -1;
    for (LonLat ll : e.lonLat) {
        int node = graph.node(ll.lon, ll.lat);
        if (previous >= 0 && previous != node) {
            graph.edge(previous, node);
        }
        previous = node;
    }
}
```

Для отмеченных переходов есть отдельное восстановление связности: если в OSM есть `highway=crossing`, `footway=crossing`, тоннель или мост, рядом соединяются несколько компонент графа. Это не рисует переходы "по фантазии", а добавляет связку только около реально размеченных объектов:

```java
if ("node".equals(e.type) && "crossing".equals(tag(e, "highway"))) {
    connectNearbyComponents(e.lonLat.get(0), 45, components, 4);
} else if ("way".equals(e.type) && isCrossingConnectorWay(e)) {
    connectNearbyComponents(e.lonLat.get(0), 35, components, 3);
    connectNearbyComponents(e.lonLat.get(e.lonLat.size() - 1), 35, components, 3);
}
```

## Ошибка, которую легко допустить: Web Mercator не равен наземным метрам

Большая часть геометрии хранится в Web Mercator. Это удобно для JTS-операций: пересечений, расстояний до линии, bounding boxes и рендера.

Но координаты Web Mercator нельзя бездумно использовать как реальные метры на земле. На широте Казани масштаб заметно отличается от наземного. Если считать длину ребра так:

```java
double d = Math.hypot(a.x - b.x, a.y - b.y);
```

граф начинает завышать расстояния. Визуально это проявилось просто: при ограничении 1 км линии покрывали примерно 500-600 метров реального пешего пути.

Исправление:

- длина ребра графа считается через haversine по широте и долготе;
- Dijkstra работает уже с реальными метрами;
- Web Mercator остается для топологии и рендера;
- пороги близости к линии переводятся с учетом локальной широты.

Схематично:

```java
double distance = haversineMeters(na.lat, na.lon, nb.lat, nb.lon);
na.edges.add(new GraphEdge(b, distance));
nb.edges.add(new GraphEdge(a, distance));
```

После этого проверочный маршрут от остановки "Разъезд Восстания" до границы Лебяжьего стал сопоставим с независимой трассировкой, а не с меркаторной иллюзией.

## Как находятся входы в лес

В общем режиме входы получаются сэмплированием границ полигонов. Берется граница леса или парка, на нее ставятся точки с заданным шагом, потом они привязываются к ближайшим узлам графа и дедуплицируются.

В режиме Лебяжьего подход другой. Там вход это не "любая ближайшая точка зеленого полигона", а пересечение пешеходного графа с границей ООПТ. Слой леса полностью заменяется слоем кадастровой/ООПТ-границы.

Это принципиально: иначе маршруты в режиме Лебяжьего начинают вести в обычные зеленые зоны рядом, а не к юридической границе ООПТ.

Ключевой фрагмент: берем границу JTS-полигона, смотрим ребра графа около envelope участка и оставляем те, которые пересекают или почти касаются границы. Узел входа выбирается с той стороны ребра, которая ближе к boundary, потом привязывается к ближайшему узлу графа и дедуплицируется.

```java
Geometry boundary = area.geometry.getBoundary();
Envelope env = new Envelope(area.geometry.getEnvelopeInternal());
env.expandBy(snapDistance);

for (GraphNode from : graph.nodes) {
    for (GraphEdge edge : from.edges) {
        GraphNode to = graph.nodes.get(edge.to);
        if (!env.intersects(from.x, from.y) && !env.intersects(to.x, to.y)) {
            continue;
        }
        boolean fromInside = area.geometry.covers(point(from));
        boolean toInside = area.geometry.covers(point(to));
        LineString segment = line(from, to);
        if (fromInside == toInside && segment.distance(boundary) > 1.5) {
            continue;
        }
        GraphNode node = boundary.distance(point(from)) <= boundary.distance(point(to))
                ? from : to;
        Nearest nearest = graph.nearest(node.x, node.y, snapDistance);
        // nearest.nodeId becomes entry id after deduplication
    }
}
```

## Поиск ближайшего входа

Наивно можно было бы запускать Dijkstra от каждого дома до всех входов. Но домов много, входов тоже много.

В проекте используется multi-source Dijkstra:

1. Все входы кладутся в очередь как источники с расстоянием `0`.
2. Алгоритм распространяется по графу до лимита, например 5000 метров.
3. Для каждого узла графа запоминается ближайший источник-вход.
4. Каждый дом привязывается к ближайшему узлу графа и получает вход и расстояние из результата Dijkstra.

Так за один проход получается и ближайший вход для каждого дома, и дерево кратчайших путей от входов к назначенным домам.

В Java это обычная очередь с приоритетом. Отличие от "поиска от дома" только в инициализации: источниками являются сразу все входы.

```java
double[] distance = new double[nodes.size()];
int[] parent = new int[nodes.size()];
String[] source = new String[nodes.size()];
Arrays.fill(distance, Double.POSITIVE_INFINITY);
Arrays.fill(parent, -1);

PriorityQueue<State> pq = new PriorityQueue<>(
        Comparator.comparingDouble(s -> s.distance));
for (Entry entry : entries) {
    distance[entry.graphNodeId] = 0;
    parent[entry.graphNodeId] = entry.graphNodeId;
    source[entry.graphNodeId] = entry.id;
    pq.add(new State(entry.graphNodeId, 0));
}

while (!pq.isEmpty()) {
    State s = pq.poll();
    if (s.distance != distance[s.nodeId] || s.distance > maxDistance) {
        continue;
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
```

Эти деревья затем сохраняются в `*-entry-trees.geojson` и рисуются на PNG.

## Ограничение по расстоянию

Базовый расчет для лесов и парков ограничен 5 км пешком. Все, что дальше, не рассматривается.

Для Лебяжьего дополнительно были сделаны отдельные прогоны:

```text
lebyazhye-01km.*
lebyazhye-02km.*
...
lebyazhye-10km.*
```

Это нужно не только для картинки. По росту `house-assignments.csv` и `entry-trees.geojson` видно, как лес постепенно "подключает" разные районы города по мере увеличения допустимой пешей дистанции.

![Лебяжье, ограничение 1 км пешком](https://raw.githubusercontent.com/Eljah/tizkererlekurman/master/docs/habr-images/lebyazhye-01km.jpg)

![Лебяжье, ограничение 5 км пешком](https://raw.githubusercontent.com/Eljah/tizkererlekurman/master/docs/habr-images/lebyazhye-05km.jpg)

![Лебяжье, ограничение 10 км пешком](https://raw.githubusercontent.com/Eljah/tizkererlekurman/master/docs/habr-images/lebyazhye-10km.jpg)

## Что рендерится

На выходе для каждого режима генерируются:

- `<mode>-entrances.csv`: входы и их веса;
- `<mode>-house-assignments.csv`: дом, вход и расстояние;
- `<mode>-areas.geojson`: полигоны зеленых зон;
- `<mode>-entry-trees.geojson`: деревья маршрутов;
- `<mode>.png`: итоговая визуализация.

На PNG есть два ключевых слоя.

Первый слой это зеленый градиент внутри леса. Чем больше вес ближайших входов на данном краю, тем зеленее соответствующая часть территории. Для Лебяжьего градиент считается как единая непрерывная поверхность по всем кадастровым участкам, а не как отдельные круги вокруг входов. Иначе на стыках участков появляются резкие цветовые артефакты.

Именно поэтому для Лебяжьего сначала создается общий `Area`-mask по всем участкам, а затем поверх него считается поле влияния всех входов сразу:

```java
Shape oldClip = g.getClip();
g.setClip(areaMask(result.areas, b, width, height));

for (int gy = 0; gy < heat.length; gy++) {
    for (int gx = 0; gx < heat[gy].length; gx++) {
        double value = 0;
        for (Entry entry : result.entries) {
            double distance = Math.hypot(wx - entry.x, wy - entry.y);
            double normalizedWeight = entry.weight / (double) maxWeight;
            value += normalizedWeight
                    / Math.pow(1.0 + distance / influenceMeters, 1.8);
        }
        heat[gy][gx] = value;
    }
}
g.setClip(oldClip);
```

Это уже не набор локальных кругов вокруг точек, а непрерывная поверхность по всей территории ООПТ. На стыках кадастровых участков нет независимого пересчета цвета, потому что клип общий.

Второй слой это синие деревья маршрутов. От каждого входа рисуются линии к домам, которые назначены именно этому входу. Чем больше вес входа, тем ярче и заметнее дерево. На самих входах подписывается число домохозяйств.

Рендер также сохраняет одинаковый масштаб по горизонтали и вертикали: метры на пиксель не должны отличаться по осям, иначе карта визуально искажает расстояния.

## Кадастр и Лебяжье

Для Лебяжьего был задан строгий список кадастровых участков. Среди них:

```text
16:50:290201:33
16:50:000000:30568
16:50:000000:30564
16:50:000000:30563
16:50:000000:29802
16:50:000000:41043
16:50:000000:18847
16:50:190401:7
16:50:000000:21245
16:50:000000:29961
```

По кадастровому кэшу отдельно строились гипотезы, какие участки могут относиться к ООПТ:

- участки, где явно указан Лебяжий или ООПТ;
- участки с видом разрешенного использования "охрана природных территорий";
- участки с водными объектами в природоохранном контексте;
- участки, где Лебяжье встречается в адресе или описании.

Но для текущего режима `lebyazhye` используется не гипотеза, а строгий whitelist участков. Это делает результат воспроизводимым: карта отвечает на вопрос "что происходит в этих границах", а не "что мы предположили похожим на ООПТ".

## Логи и воспроизводимость

Каждый этап пишет прогресс и итоговые пути:

```text
Loading OSM
Loading apartment hints
Extracting houses
Building walking graph
Running all-forest-park
Running Lebyazhye
Writing CSV/GeoJSON/PNG
```

Логи сохраняются в:

```text
logs/tizkererlekurman-<timestamp>.log
```

Типовой запуск:

```powershell
mvn -DskipTests package
D:\Java\jdk-11.0.15\bin\java.exe -Xmx6g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar
```

Быстрый smoke-test:

```powershell
D:\Java\jdk-11.0.15\bin\java.exe -Xmx2g -jar target\tizkererlekurman-1.0.0-SNAPSHOT.jar --limit-houses 500 --sample-step-m 250 --lebyazhye-sample-step-m 20 --image-width 1400 --image-height 1200
```

## Что получилось

Проект дает не просто "зону вокруг леса", а набор данных:

- какие дома имеют пеший доступ к конкретной зеленой зоне;
- через какие входы они туда попадают;
- какие входы перегружены потенциальным спросом;
- где граница леса работает как городской интерфейс;
- как меняется картина при 1-10 км пешего расстояния.

Самый полезный вывод для меня: граница зеленой зоны это не абстрактная линия. У нее есть активные и пассивные участки. Активность задается не площадью леса, а тем, как к этой границе подключена городская ткань: дома, переходы, дворы, проезды и тропинки.

## Ограничения

У подхода есть честные ограничения:

- качество результата зависит от полноты OSM-переходов и дворовых связей;
- квартирность известна не всегда, часть домов получает вес `1`;
- юридические границы ООПТ лучше брать из официальных или кадастровых источников, а не из OSM;
- routing не учитывает качество пути: освещение, грязь, безопасность, уклон, заборы;
- дворовые проходы могут быть физически закрыты, даже если геометрически выглядят доступными.

Даже с этими ограничениями расчет полезнее простых окружностей. Он показывает не "кто живет рядом с лесом", а "кто реально подключен к его входам по городской сети".

## Что можно улучшить

Следующие шаги:

- валидировать отдельные маршруты через OsmAnd, OSRM или Valhalla;
- добавить штрафы за переходы через крупные дороги;
- учитывать качество покрытия, освещение и уклоны;
- лучше восстанавливать квартирность по кадастру, этажности и площади здания;
- сделать интерактивную карту, где можно выбрать вход и увидеть его дерево домов;
- сравнивать сценарии: новый переход, новая тропинка, закрытый проезд.

Такой подход применим не только к лесам. Точно так же можно считать школы, остановки, поликлиники, набережные, пляжи и любые городские объекты, где важно не расстояние по прямой, а реальная пешая связность.
