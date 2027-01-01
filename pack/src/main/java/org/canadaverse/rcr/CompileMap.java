package org.canadaverse.rcr;

import com.graphhopper.reader.osm.GraphHopperOSM;
import com.graphhopper.routing.ev.RoadClass;
import com.graphhopper.util.FetchMode;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import static org.canadaverse.rcr.Geo.*;

/** Converts one reference-complete car extract into a read-only mobile graph and per-grid through points. */
public final class CompileMap {
    record Approach(P at, double rank, String street) {}
    public static void main(String[] args) throws Exception {
        Path region=Path.of(args[0]).toAbsolutePath();
        Path dir=region.resolve("graph");
        var h=new GraphHopperOSM();
        RoadGraph.configure(h);
        h.setGraphHopperLocation(dir.toString());
        h.setOSMFile(region.resolve("region.osm.pbf").toString());
        h.setMinNetworkSize(110);
        h.setWayPointMaxDistance(1.5);
        System.out.println("Preparing roads and turn restrictions");
        h.importOrLoad();
        var graph=h.getGraphHopperStorage();
        System.out.printf(Locale.ROOT,"Road graph: %,d nodes / %,d edges%n",graph.getNodes(),graph.getEdges());
        var access=h.getEncodingManager().getEncoder("car").getAccessEnc();
        var road=h.getEncodingManager().getEnumEncodedValue("road_class",RoadClass.class);
        int[] degree=new int[graph.getNodes()];
        var edges=graph.getAllEdges();
        while(edges.next()) if(edges.get(access)||edges.getReverse(access)) {
            degree[edges.getBaseNode()]++;
            degree[edges.getAdjNode()]++;
        }
        Map<Integer,List<Approach>> options=new TreeMap<>();
        edges=graph.getAllEdges();
        while(edges.next()) {
            if(!edges.get(access) && !edges.getReverse(access)) continue;
            if(degree[edges.getBaseNode()]<2 || degree[edges.getAdjNode()]<2 || edges.getDistance()<35) continue;
            var rc=edges.get(road);
            if(rc==RoadClass.MOTORWAY || rc==RoadClass.TRUNK || rc==RoadClass.SERVICE || rc==RoadClass.TRACK) continue;
            var line=edges.fetchWayGeometry(FetchMode.ALL);
            double offset=0;
            int samples=Math.max(1,(int)Math.ceil(edges.getDistance()/360));
            int j=0;
            for(int i=1;i<line.size() && j<samples;i++) {
                P a=new P(line.getLat(i-1),line.getLon(i-1)), b=new P(line.getLat(i),line.getLon(i));
                double len=a.distance(b);
                while(j<samples && (j+.5)*edges.getDistance()/samples<=offset+len && len>0) {
                    P p=a.toward(b,((j++ +.5)*edges.getDistance()/samples-offset)/len);
                    int cell=p.key();
                    if(margin(cell,p)<65) continue;
                    double rank=p.distance(center(cell)) + (rc==RoadClass.PRIMARY?240:0)
                        + (edges.getName().isEmpty()?130:0) + (edges.get(access)&&edges.getReverse(access)?0:50);
                    options.computeIfAbsent(cell,unused->new ArrayList<>()).add(new Approach(p,rank,edges.getName()));
                }
                offset+=len;
            }
        }
        int count=0;
        try(var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(region.resolve("targets.bin"))))) {
            out.writeInt(0x52435231);
            out.writeInt(options.size());
            for(var cell:options.entrySet()) {
                var list=cell.getValue();
                list.sort(Comparator.comparingDouble(Approach::rank));
                List<Approach> picks=new ArrayList<>();
                // Keep angular diversity: edge approaches for crossing a zone and inner points for more streets.
                for(Approach a:list) {
                    if(picks.stream().allMatch(b->a.at.distance(b.at)>370)) picks.add(a);
                    if(picks.size()>=14) break;
                }
                out.writeInt(cell.getKey());out.writeInt(picks.size());
                for(Approach a:picks) {
                    out.writeDouble(a.at.lat());out.writeDouble(a.at.lon());out.writeUTF(a.street);
                    count++;
                }
            }
        }
        System.out.println(options.size()+" squares with "+count+" public road candidates");
        h.close();
    }
}
