package org.canadaverse.rcr;

import static org.canadaverse.rcr.Geo.*;
import com.graphhopper.*;
import com.graphhopper.util.*;
import com.graphhopper.routing.AlgorithmOptions;
import com.graphhopper.routing.ch.CHRoutingAlgorithmFactory;
import com.graphhopper.routing.querygraph.QueryGraph;
import com.graphhopper.routing.util.DefaultEdgeFilter;
import com.graphhopper.routing.util.TraversalMode;
import com.graphhopper.storage.index.QueryResult;
import com.graphhopper.util.shapes.GHPoint;
import java.io.*;
import java.util.*;

/** One read-only region. Caller confines route computation to a background dispatcher. */
public final class Roads implements AutoCloseable {
    public record Via(P point, String street) {}
    public record Turn(double at, int sign, String words, String road,int elapsedSec) {
        public Turn(double at,int sign,String words,String road) { this(at,sign,words,road,0); }
    }
    public record Trip(List<P> line, List<Turn> turns, double meters, int seconds, List<Double> viaMeters) {
        public Trip(List<P> line, List<Turn> turns, double meters, int seconds) {
            this(line,turns,meters,seconds,Collections.emptyList());
        }
    }
    public static final class NoRoute extends IllegalStateException {
        public NoRoute(String why) { super(why); }
    }
    private final Map<Integer,List<Via>> options=new HashMap<>();
    private final GraphHopper graph;
    public Roads(File region) throws IOException {
        try(var in=new DataInputStream(new BufferedInputStream(new FileInputStream(new File(region,"targets.bin"))))) {
            if(in.readInt()!=0x52435231) throw new IOException("Unsupported map");
            int count=in.readInt();
            if(count<1 || count>500000) throw new IOException("Map index unavailable");
            for(int i=0;i<count;i++) {
                int key=in.readInt(), n=in.readInt();
                if(n<=0 || n>20) throw new IOException("Invalid map index");
                List<Via> via=new ArrayList<>(n);
                for(int j=0;j<n;j++) {
                    var p=new P(in.readDouble(),in.readDouble());
                    if(p.key()!=key) throw new IOException("Inconsistent road index");
                    via.add(new Via(p,in.readUTF()));
                }
                options.put(key,Collections.unmodifiableList(via));
            }
        }
        graph=RoadGraph.open(new File(region,"graph").getAbsolutePath());
    }
    public List<Via> points(int key) { return options.getOrDefault(key,Collections.emptyList()); }
    public Set<Integer> cells() { return Collections.unmodifiableSet(options.keySet()); }
    public void close() { graph.close(); }

    // Snap each candidate once for a whole comparison. GraphHopper uses a temporary
    // read-only overlay, including the directed edges and the road pack's turn costs.
    // The winning plan still goes through the full directions and snap checks below.
    final class Comparison {
        private final Map<P,QueryResult> snaps=new LinkedHashMap<>();
        private final QueryGraph overlay;
        private final CHRoutingAlgorithmFactory factory;
        private final AlgorithmOptions settings;
        Comparison(P start,P finish,Set<Integer> keys) {
            var filter=DefaultEdgeFilter.allEdges(graph.getEncodingManager().getEncoder("car"));
            var candidates=new LinkedHashSet<P>();
            candidates.add(start);candidates.add(finish);
            for(int k:keys) for(var via:points(k)) candidates.add(via.point);
            for(P p:candidates) {
                boolean endpoint=p.equals(start)||p.equals(finish);
                var q=graph.getLocationIndex().findClosest(p.lat(),p.lon(),filter);
                if(q.isValid() && q.getQueryDistance()<=(endpoint?180:45)) snaps.put(p,q);
                else if(endpoint) throw new NoRoute((p.equals(start)?"Start":"Finish")+" is too far from a mapped road.");
            }
            var ch=graph.getGraphHopperStorage().getCHGraph(RoadGraph.PROFILE);
            factory=new CHRoutingAlgorithmFactory(ch);
            overlay=QueryGraph.create(ch,new ArrayList<>(snaps.values()));
            settings=AlgorithmOptions.start().algorithm(Parameters.Algorithms.DIJKSTRA_BI)
                .weighting(factory.getWeighting()).traversalMode(TraversalMode.EDGE_BASED).build();
        }
        Trip leg(P a,P b) {
            var source=snaps.get(a);var target=snaps.get(b);
            if(source==null||target==null) return null;
            var path=factory.createAlgo(overlay,settings).calcPath(source.getClosestNode(),target.getClosestNode());
            if(!path.isFound()) return null;
            var shape=path.calcPoints();
            List<P> line=new ArrayList<>(shape.size());
            for(int i=0;i<shape.size();i++) line.add(new P(shape.getLat(i),shape.getLon(i)));
            return new Trip(line,Collections.emptyList(),path.getDistance(),(int)Math.round(path.getTime()/1000.));
        }
    }

    Trip calculate(List<P> via, boolean instructions, boolean through) {
        List<GHPoint> stops=new ArrayList<>();
        for(P p:via) stops.add(new GHPoint(p.lat(),p.lon()));
        var req=new GHRequest(stops).setProfile(RoadGraph.PROFILE).setLocale(Locale.ENGLISH)
                .putHint("instructions",instructions).putHint("way_point_max_distance",0);
        if(through) req.putHint("ch.disable",true).putHint(Parameters.Routing.PASS_THROUGH,true)
            .putHint(Parameters.Routing.HEADING_PENALTY,1200.);
        var response=graph.route(req);
        if(response.hasErrors()) return null;
        var result=response.getBest();
        PointList fixed=result.getWaypoints();
        if(stops.size()!=fixed.size()) return null;
        for(int i=0;i<stops.size();i++) {
            P p=via.get(i);
            if(p.distance(new P(fixed.getLat(i),fixed.getLon(i)))>(i==0||i==stops.size()-1?180:45)) return null;
        }
        PointList shape=result.getPoints();
        List<P> line=new ArrayList<>(shape.size());
        for(int i=0;i<shape.size();i++) line.add(new P(shape.getLat(i),shape.getLon(i)));
        List<Turn> turns=new ArrayList<>();
        var viaMeters=new ArrayList<Double>();
        if(instructions) {
            Translation en=graph.getTranslationMap().getWithFallBack(Locale.ENGLISH);
            double at=0;
            long millis=0;
            for(Instruction instr:result.getInstructions()) {
                int sign=instr.getSign();
                if(sign==Instruction.REACHED_VIA) viaMeters.add(at);
                if(sign!=Instruction.REACHED_VIA && sign!=Instruction.FINISH &&
                        !(sign==Instruction.CONTINUE_ON_STREET && !turns.isEmpty() && instr.getName().equals(turns.get(turns.size()-1).road))) {
                    String words=instr.getTurnDescription(en);
                    if(words.length()>0) words=Character.toUpperCase(words.charAt(0))+words.substring(1);
                    turns.add(new Turn(at,sign,words,instr.getName(),(int)(millis/1000)));
                }
                at+=instr.getDistance();
                millis+=instr.getTime();
            }
            turns.add(new Turn(result.getDistance(),Instruction.FINISH,"Arrive at your destination","",(int)(result.getTime()/1000)));
        }
        return new Trip(Collections.unmodifiableList(line), Collections.unmodifiableList(turns),
                result.getDistance(),(int)Math.round(result.getTime()/1000.0),Collections.unmodifiableList(viaMeters));
    }
}
