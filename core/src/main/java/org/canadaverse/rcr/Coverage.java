package org.canadaverse.rcr;

import java.util.*;
import static org.canadaverse.rcr.Geo.*;

/** Distance estimates in selected cells only. A short raster interval counts a return on
 * the same road once even if an intermediate via point split the original geometry. */
public final class Coverage {
    private static final double INTERVAL=8;
    private final Set<Integer> keys;
    private final Map<Integer,Map<Long,Double>> strips=new HashMap<>();
    private static final double SCALE=longitudeScale(43.55);
    private final Map<Integer,Double> zones=new HashMap<>();
    private static int area(long id) {
        int along=(int)(id>>32),across=((int)id)>>1;
        boolean horizontal=(id&1)!=0;
        return Density.id((horizontal?across:along)*INTERVAL/LAT,(horizontal?along:across)*INTERVAL/SCALE);
    }
    private void store(Map<Long,Double> samples,long id,double metres) {
        Double old=samples.putIfAbsent(id,metres);
        if(old!=null && old>=metres) return;
        if(old!=null) samples.put(id,metres);
        zones.merge(area(id),metres-(old==null?0:old),Double::sum);
    }
    public double inZone(int key,int id) {
        return Density.square(id)==key ? zones.getOrDefault(id,0.) : 0;
    }
    public Coverage(Collection<Integer> keys) { this.keys=new HashSet<>(keys); }
    public void add(List<P> line) {
        for(int i=1;i<line.size();i++) {
            P a=line.get(i-1),b=line.get(i);
            double length=a.distance(b);
            if(length<.1) continue;
            if(a.key()==b.key() && !keys.contains(a.key())) continue;
            // Fixed axes keep reversed traversals and partial retraces on the same samples.
            double scale=longitudeScale(43.55);
            double x1=a.lon()*scale, y1=a.lat()*LAT, x2=b.lon()*scale, y2=b.lat()*LAT;
            boolean horizontal=Math.abs(x2-x1)>=Math.abs(y2-y1);
            double first=horizontal?x1:y1,last=horizontal?x2:y2;
            double units=Math.abs(last-first);
            long from=(long)Math.ceil(Math.min(first,last)/INTERVAL);
            long to=(long)Math.ceil(Math.max(first,last)/INTERVAL);
            for(long j=from;j<to;j++) {
                P p=a.toward(b,(j*INTERVAL-first)/(last-first));
                int key=p.key();
                if(!keys.contains(key)) continue;
                long across=Math.round((horizontal?p.lat()*LAT:p.lon()*scale)/INTERVAL);
                long id=(j<<32) ^ ((across & 0x7fffffffL)<<1) ^ (horizontal?1:0);
                store(strips.computeIfAbsent(key,k->new HashMap<>()),id,INTERVAL*length/units);
            }
        }
    }
    public Map<Integer,Double> totals() {
        Map<Integer,Double> result=new LinkedHashMap<>();
        for(int key:keys) {
            double value=0;
            var samples=strips.get(key);
            if(samples!=null) for(double n:samples.values()) value+=n;
            result.put(key,value);
        }
        return Collections.unmodifiableMap(result);
    }
    public static double sum(Map<Integer,Double> totals) {
        double sum=0;
        for(double m:totals.values()) sum+=m;
        return sum;
    }
    public void merge(Coverage other) {
        for(var entry:other.strips.entrySet()) {
            if(!keys.contains(entry.getKey())) continue;
            var to=strips.computeIfAbsent(entry.getKey(),k->new HashMap<>());
            for(var sample:entry.getValue().entrySet()) store(to,sample.getKey(),sample.getValue());
        }
    }
    public double extra(Coverage other,int key) {
        var more=other.strips.get(key);
        if(more==null) return 0;
        var current=strips.get(key);
        double sum=0;
        for(var e:more.entrySet()) if(current==null||!current.containsKey(e.getKey())) sum+=e.getValue();
        return sum;
    }
    public double extraHeat(Coverage other,int key,Density density) {
        var more=other.strips.get(key);
        if(more==null || density.zones(key).isEmpty()) return 0;
        var current=strips.get(key);
        var delta=new HashMap<Integer,Double>();
        for(var e:more.entrySet()) if(current==null||!current.containsKey(e.getKey()))
            delta.merge(area(e.getKey()),e.getValue(),Double::sum);
        double bonus=0;
        for(var e:delta.entrySet()) {
            double m=inZone(key,e.getKey());
            bonus+=density.bonus(e.getKey(),m+e.getValue())-density.bonus(e.getKey(),m);
        }
        return bonus;
    }
}
