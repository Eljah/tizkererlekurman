package ru.tizkererlekurman;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.io.*;

/** Export ONLY aggregated map cells and forest entrance loads; no addresses,
 * cadastral records, or individual house IDs are published. */
final class UrmanRunExport {
    static final ObjectMapper JSON = new ObjectMapper();
    static final double LAT=55.8,LON=49.1,CELL=250, DY=CELL/111320.0, DX=CELL/(111320.0*Math.cos(Math.toRadians(LAT)));
    static final int[] BINS={250,500,1000,2000,3000,5000};
    static final String[] MODES={"all","lebyazhye"}, FILES={"all-forest-park","lebyazhye"};
    static class Route {
        final CodificatorWeights.Home h; final String entry; final double elon,elat,distance;
        Route(String[] a){h=new CodificatorWeights.Home(Long.parseLong(a[1]),Double.parseDouble(a[2]),Double.parseDouble(a[3]),Integer.parseInt(a[4]));entry=a[5];elon=Double.parseDouble(a[6]);elat=Double.parseDouble(a[7]);distance=Double.parseDouble(a[8]);if(h.old<1||!Double.isFinite(distance)||distance<0||!Double.isFinite(h.lon)||!Double.isFinite(h.lat))throw new IllegalArgumentException("Invalid route row");}
    }
    static List<Route> read(Path p,Map<Long,CodificatorWeights.Home> all) throws IOException{
        List<Route> routes=new ArrayList<>(); Set<Long> seen=new HashSet<>();
        try(BufferedReader reader=Files.newBufferedReader(p)){
            String header=reader.readLine();
            if(!"mode,house_id,house_lon,house_lat,flats,entry_id,entry_lon,entry_lat,distance_m".equals(header))throw new IOException("Unexpected CSV header "+p);
            for(String line;(line=reader.readLine())!=null;){
                if(line.isBlank())continue;
                Route r=new Route(line.split(",",-1));
                if(!seen.add(r.h.id))throw new IOException("Repeated house ID "+r.h.id);
                CodificatorWeights.Home old=all.putIfAbsent(r.h.id,r.h);
                if(old!=null&&(old.lon!=r.h.lon||old.lat!=r.h.lat||old.old!=r.h.old))throw new IOException("Inconsistent house "+r.h.id);
                routes.add(r);
            }
        }
        if(routes.isEmpty())throw new IOException("No routes "+p);
        return routes;
    }
    static String blob(Path p)throws Exception{
        byte[] b=Files.readAllBytes(p);
        MessageDigest sha=MessageDigest.getInstance("SHA-1");
        sha.update(("blob "+b.length+"\0").getBytes(StandardCharsets.UTF_8));
        StringBuilder s=new StringBuilder();for(byte x:sha.digest(b))s.append(String.format("%02x",x&255));return s.toString();
    }
    static void run(String[] args)throws Exception{
        if(args.length!=5)throw new IllegalArgumentException("--urmanrun-export <route-dir> <codificator.json> <site-dir> <route-commit>");
        Path route=Path.of(args[1]), catalog=Path.of(args[2]), site=Path.of(args[3]);
        Files.createDirectories(site.resolve("data"));
        Map<Long,CodificatorWeights.Home> homes=new LinkedHashMap<>();
        List<List<Route>> modes=new ArrayList<>();
        for(String f:FILES)modes.add(read(route.resolve(f+"-house-assignments.csv"),homes));
        CodificatorWeights.Result weights=CodificatorWeights.match(homes.values(),catalog);
        ObjectNode meta=JSON.createObjectNode();
        meta.put("codificatorBlob",blob(catalog));meta.put("routeCommit",args[4]);meta.put("codificatorRecords",weights.rows);meta.put("positive",weights.positive);
        meta.put("uniqueAssignedHouses",homes.size());meta.put("matched",weights.weights.size());meta.put("ambiguous",weights.ambiguous);meta.put("conflicting",weights.conflicting);
        meta.put("gridM",250);meta.put("lonStep",DX);meta.put("latStep",DY);meta.set("bins",JSON.valueToTree(BINS));ObjectNode ms=meta.putObject("modes");
        for(int i=0;i<MODES.length;i++){
            Map<String,double[]> cells=new LinkedHashMap<>();Map<String,double[]> entrances=new LinkedHashMap<>();
            long total=0,old=0,matched=0;double sum=0,oldSum=0;long[] bins=new long[BINS.length];
            for(Route r:modes.get(i)){
                int w=weights.weight(r.h);
                int x=(int)Math.floor((r.h.lon-LON)/DX),y=(int)Math.floor((r.h.lat-LAT)/DY);
                double[] c=cells.computeIfAbsent(x+","+y,k->{double[] a=new double[8+BINS.length];a[0]=x;a[1]=y;return a;});
                c[2]++;c[3]+=w;c[4]+=r.h.old;c[5]+=w*r.distance;c[6]+=r.distance;
                if(weights.weights.containsKey(r.h.id)){c[7]++;matched++;}
                for(int b=0;b<BINS.length;b++)if(r.distance<=BINS[b]){c[8+b]+=w;bins[b]+=w;}
                double[] e=entrances.computeIfAbsent(r.entry,k->new double[]{r.elat,r.elon,0,0});e[2]+=w;e[3]++;
                total+=w;old+=r.h.old;sum+=w*r.distance;oldSum+=r.h.old*r.distance;
            }
            ObjectNode data=JSON.createObjectNode();ArrayNode ca=data.putArray("cells"),ea=data.putArray("entries");
            long cellTotal=0,entryTotal=0;
            for(double[] c:cells.values()){cellTotal+=(long)c[3];ArrayNode a=ca.addArray();for(int j=0;j<c.length;j++)a.add(Math.round(c[j]));}
            for(double[] e:entrances.values()){entryTotal+=(long)e[2];ArrayNode a=ea.addArray();a.add(Math.round(e[0]*1e6)/1e6);a.add(Math.round(e[1]*1e6)/1e6);a.add((long)e[2]);a.add((long)e[3]);}
            if(total!=cellTotal||total!=entryTotal)throw new IllegalStateException("Weight conservation");
            JSON.writeValue(site.resolve("data/"+MODES[i]+".json").toFile(),data);
            ObjectNode m=ms.putObject(MODES[i]);m.put("houses",modes.get(i).size());m.put("oldWeight",old);m.put("weight",total);m.put("matched",matched);m.put("meanM",Math.round(sum/total));m.put("oldMeanM",Math.round(oldSum/old));m.set("bins",JSON.valueToTree(bins));m.put("cells",cells.size());m.put("entries",entrances.size());
            JsonNode areas=JSON.readTree(route.resolve(FILES[i]+"-areas.geojson").toFile());
            ArrayNode features=(ArrayNode)areas.path("features");
            int chunks=0;
            for(int start=0;start<features.size();start+=800){
                ObjectNode collection=JSON.createObjectNode();collection.put("type","FeatureCollection");ArrayNode fs=collection.putArray("features");
                for(int j=start;j<Math.min(start+800,features.size());j++){
                    JsonNode f=features.get(j);ObjectNode o=fs.addObject();o.put("type","Feature");o.set("geometry",f.path("geometry"));o.putObject("properties");
                }
                JSON.writeValue(site.resolve("data/"+MODES[i]+"-areas-"+chunks++ +".json").toFile(),collection);
            }
            m.put("areaChunks",chunks);
        }
        JSON.writeValue(site.resolve("data/manifest.json").toFile(),meta);
        System.out.println(meta.toPrettyString());
    }
}
