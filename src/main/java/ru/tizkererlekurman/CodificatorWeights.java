package ru.tizkererlekurman;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.index.strtree.STRtree;
import java.nio.file.*;
import java.util.*;

/** Conservative 1:1 match: a residential centroid strictly inside a catalog
 * polygon, and exactly one residential centroid for that catalog row.
 * No nearest-address guesses; unknown/non-polygon entries keep legacy weight. */
final class CodificatorWeights {
    static final ObjectMapper JSON = new ObjectMapper();
    static final GeometryFactory GF = new GeometryFactory();
    static final class Home {
        final long id; final double lon,lat; final int old;
        Home(long id,double lon,double lat,int old){this.id=id;this.lon=lon;this.lat=lat;this.old=old;}
    }
    static final class Row {
        final int flats; final Geometry geometry;
        Row(int flats,Geometry geometry){this.flats=flats;this.geometry=geometry;}
    }
    static final class Result {
        final Map<Long,Integer> weights = new HashMap<>();
        int rows, positive, ambiguous, conflicting, invalid;
        int weight(Home h){return weights.getOrDefault(h.id,h.old);}
    }
    static Result match(Collection<Home> homes, Path catalog) throws Exception {
        JsonNode items = JSON.readTree(catalog.toFile());
        if (!items.isArray()) throw new IllegalArgumentException("Expected codificator array");
        Result result = new Result();
        STRtree index = new STRtree();
        for(JsonNode item:items){
            result.rows++;
            int flats=item.path("flats").asInt(0);
            if(flats<=0) continue;
            result.positive++;
            try {
                JsonNode raw=item.path("houseGeomGeoJson");
                JsonNode g=raw.isTextual()?JSON.readTree(raw.asText()):raw;
                Geometry geom=geometry(g);
                if(geom==null||geom.isEmpty()){result.invalid++;continue;}
                index.insert(geom.getEnvelopeInternal(),new Row(flats,geom));
            } catch(RuntimeException | java.io.IOException ex){result.invalid++;}
        }
        index.build();
        Map<Long,Row> candidates=new HashMap<>();
        Map<Row,Integer> counts=new IdentityHashMap<>();
        for(Home h:homes){
            Point p=GF.createPoint(new Coordinate(h.lon,h.lat));
            Row only=null; int n=0;
            for(Object obj:index.query(p.getEnvelopeInternal())){
                Row row=(Row)obj;
                if(contains(row.geometry,h.lon,h.lat)){only=row;n++;}
            }
            if(n==1){candidates.put(h.id,only);counts.merge(only,1,Integer::sum);}
            else if(n>1)result.ambiguous++;
        }
        candidates.forEach((id,row)->{
            if(counts.get(row)==1)result.weights.put(id,row.flats);
            else result.conflicting++;
        });
        return result;
    }
    // Identical even/odd predicate to the initial historical export.
    static boolean contains(Geometry g,double x,double y){
        if(g instanceof Polygon){
            Polygon p=(Polygon)g;
            if(!inside(p.getExteriorRing().getCoordinates(),x,y))return false;
            for(int i=0;i<p.getNumInteriorRing();i++)
                if(inside(p.getInteriorRingN(i).getCoordinates(),x,y))return false;
            return true;
        }
        for(int i=0;i<g.getNumGeometries();i++)if(contains(g.getGeometryN(i),x,y))return true;
        return false;
    }
    static boolean inside(Coordinate[] ring,double x,double y){
        boolean result=false;
        for(int i=0,j=ring.length-1;i<ring.length;j=i++){
            Coordinate a=ring[i],b=ring[j];
            if((a.y>y)!=(b.y>y)&&x<(b.x-a.x)*(y-a.y)/(b.y-a.y)+a.x)result=!result;
        }
        return result;
    }
    static Geometry geometry(JsonNode g){
        if(g==null)return null;
        JsonNode c=g.path("coordinates");
        switch(g.path("type").asText()){
            case "Polygon": return polygon(c);
            case "MultiPolygon":
                Polygon[] polys=new Polygon[c.size()];
                for(int i=0;i<c.size();i++)polys[i]=polygon(c.get(i));
                return GF.createMultiPolygon(polys);
            default:return null;
        }
    }
    static Polygon polygon(JsonNode rings){
        LinearRing shell=ring(rings.get(0));
        LinearRing[] holes=new LinearRing[Math.max(0,rings.size()-1)];
        for(int i=0;i<holes.length;i++)holes[i]=ring(rings.get(i+1));
        return GF.createPolygon(shell,holes);
    }
    static LinearRing ring(JsonNode points){
        Coordinate[] c=new Coordinate[points.size()];
        for(int i=0;i<c.length;i++)c[i]=new Coordinate(points.get(i).get(0).asDouble(),points.get(i).get(1).asDouble());
        return GF.createLinearRing(c);
    }
    static List<App.House> apply(List<App.House> houses,Path catalog,App.Log log) throws Exception{
        List<Home> homes=new ArrayList<>();
        for(App.House h:houses)homes.add(new Home(h.id,h.lon,h.lat,h.flats));
        Result result=match(homes,catalog);
        List<App.House> updated=new ArrayList<>();
        for(App.House h:houses)updated.add(new App.House(h.id,h.x,h.y,h.lon,h.lat,result.weights.getOrDefault(h.id,h.flats),h.buildingType));
        log.stage(null,"Codificator: "+result.rows+" rows, "+result.weights.size()+" unique matched homes, "+result.ambiguous+" ambiguous, "+result.conflicting+" conflicting");
        return updated;
    }
}
