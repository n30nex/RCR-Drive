package org.canadaverse.rcr;

import com.google.gson.*;
import java.util.*;
import static org.canadaverse.rcr.Geo.*;

/** One sixteenth of a territory cell, about 400 x 556 m. Never an individual site. */
public final class Density {
    public static final Density EMPTY = new Density(Collections.emptyMap());
    public enum Source { MAP, PHONE, TEAM, BOTH }
    public record Zone(int id, double strength, Source source, String kind) {
        public boolean hot() { return strength >= .45; }
        public boolean measured() { return source != Source.MAP; }
        public String label() {
            return switch (source) {
                case BOTH -> "Local + team drives";
                case TEAM -> "Team drives";
                case PHONE -> "Your drives";
                case MAP -> switch(kind) {
                    case "housing" -> "Apartments / condos";
                    case "plaza" -> "Retail / parking";
                    default -> "Shops";
                };
            };
        }
    }
    public record Sample(int id, int wifi, int ble, int windows) {
        public Sample {
            if(!valid(id) || wifi<0 || ble<0 || wifi>250000 || ble>250000 || windows<1 || windows>8640)
                throw new IllegalArgumentException("Invalid area totals");
        }
        // Wi-Fi candidates per five-second window, smoothed for brief visits. BLE
        // contributes to discovery totals only, never to taking or holding territory.
        public double rate() {
            return Math.min(1,wifi/(14.0*windows+36));
        }
        public boolean useful() { return wifi+ble>=12 && windows>=2; }
        public boolean shareable() { return wifi+ble>=24 && windows>=3; }
    }
    public record Stats(int zones, int measured, double metres, double weighted) {}
    private final Map<Integer,Zone> areas;
    private final Density prior;
    private final Map<Integer,List<Zone>> bySquare = new HashMap<>();
    public Density(Map<Integer,Zone> data) { this(data,null); }
    private Density(Map<Integer,Zone> data,Density prior) {
        this.prior=prior;
        areas=Collections.unmodifiableMap(new HashMap<>(data));
        for(Zone z:areas.values()) {
            if(!valid(z.id) || !(z.strength>=0 && z.strength<=1)) throw new IllegalArgumentException("Invalid area");
            bySquare.computeIfAbsent(square(z.id), k->new ArrayList<>()).add(z);
        }
        for(var list:bySquare.values())
            list.sort(Comparator.comparingDouble(Zone::strength).reversed().thenComparingInt(Zone::id));
    }
    public static int id(P p) { return id(p.lat(),p.lon()); }
    static int id(double lat,double lon) {
        return (int)Math.floor(lat*200+1e-8)*100000-(int)Math.floor(lon*200+1e-8);
    }
    public static boolean valid(int id) {
        return id/100000>=8558 && id/100000<8764 && id%100000>15910 && id%100000<=16200;
    }
    public static int square(int id) { return (id/100000/4)*10000+(id%100000+3)/4; }
    public static double y(int id) { return (id/100000)/200.; }
    public static double x(int id) { return -(id%100000)/200.; }
    public List<Zone> zones(int key) { return bySquare.getOrDefault(key,Collections.emptyList()); }
    public double strength(int id) { Zone z=areas.get(id); return z==null?0:z.strength; }
    public int size() { return areas.size(); }
    public Density fallback() { return prior==null?EMPTY:prior; }
    public int hot(int key) {
        int n=0;
        for(Zone z:zones(key)) if(z.hot()) n++;
        return n;
    }
    /** Compare opportunities within a travel band so a distant cluster can't dominate. */
    public List<Integer> suggest(P from,Collection<Integer> cells,Collection<Integer> picked) {
        Map<Integer,Double> distance=new HashMap<>(), opportunity=new HashMap<>();
        for(int k:cells) {
            if(picked.contains(k)) continue;
            double metres=from.distance(Geo.center(k));
            if(metres>30000) continue;
            double heat=0;
            for(Zone z:zones(k)) if(z.hot()) heat+=z.strength;
            distance.put(k,metres);
            opportunity.put(k,heat);
        }
        var sorted=new ArrayList<>(distance.keySet());
        sorted.sort(Comparator.comparingInt((Integer id)->(int)(distance.get(id)/5000))
                .thenComparingDouble(id->-opportunity.get(id))
                .thenComparingDouble(distance::get).thenComparingInt(Integer::intValue));
        return sorted.subList(0,Math.min(sorted.size(),24));
    }
    public static Density map(String json,String date) {
        var root=JsonParser.parseString(json).getAsJsonObject();
        if(root.get("version").getAsInt()!=1 || !root.get("date").getAsString().startsWith(date))
            throw new IllegalArgumentException("Map dates do not match");
        Map<Integer,Zone> zones=new HashMap<>();
        for(var elem:root.getAsJsonArray("areas")) {
            var row=elem.getAsJsonArray();
            int id=row.get(0).getAsInt();
            zones.put(id,new Zone(id,row.get(1).getAsInt()/100.,Source.MAP,row.get(2).getAsString()));
        }
        return new Density(zones);
    }
    public Density withHistory(Collection<Sample> local, Map<Integer,Double> team) {
        Map<Integer,double[]> observations=new HashMap<>();
        for(Sample s:local) if(s.useful() && s.wifi>0) {
            double[] values=observations.computeIfAbsent(s.id,k->new double[2]);
            double confidence=Math.min(1,s.windows/6.);
            values[0]+=s.rate()*confidence;
            values[1]+=confidence;
        }
        var all=new HashMap<>(areas);
        Set<Integer> ids=new HashSet<>(team.keySet());ids.addAll(observations.keySet());
        for(int id:ids) {
            Double remote=team.get(id);
            double[] o=observations.get(id);
            double w=remote==null?0:1;
            double n=(o==null?0:o[1])+w;
            double value=((o==null?0:o[0])+(remote==null?0:remote))/n;
            double mix=Math.min(.92, n/(n+.35));
            double score=mix*value+(1-mix)*strength(id);
            all.put(id,new Zone(id,Math.min(1,score),remote==null?Source.PHONE:o==null?Source.TEAM:Source.BOTH,""));
        }
        return ids.isEmpty()?this:new Density(all,this);
    }
    // Local street metres are counted once. Saturation rewards a second district more
    // than circling a single block with a very high historical observation rate.
    public double bonus(int area,double metres) {
        return strength(area)*1500*(-Math.expm1(-metres/650.));
    }
    public Map<Integer,Stats> stats(Planner.Plan plan) {
        var coverage=new Coverage(plan.coverage().keySet());
        coverage.add(plan.trip().line());
        Map<Integer,Stats> result=new LinkedHashMap<>();
        for(int key:plan.order()) {
            int hot=0,measured=0;
            double m=0,weighted=0;
            for(var z:zones(key)) {
                double metres=coverage.inZone(key,z.id);
                weighted+=bonus(z.id,metres);
                if(metres<50 || !z.hot()) continue;
                hot++;m+=metres;
                if(z.measured()) measured++;
            }
            result.put(key,new Stats(hot,measured,m,weighted));
        }
        return result;
    }
}
