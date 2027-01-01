package org.canadaverse.rcr;

import java.util.*;
import static org.canadaverse.rcr.Geo.*;
import static org.canadaverse.rcr.Roads.*;

/** Stateless across trips. Matching stays in a forward window so a loop does not
 * jump to its return leg at a crossing or when the start equals the destination. */
public final class Guidance {
    public record Fix(P at,long elapsedMs,double accuracy,double speed,double heading) {}
    public record Frame(P position,double along,double remaining,double toTurn,Turn turn,
                        Set<Integer> visited,boolean offRoute,boolean reroute,boolean finished,
                        int secondsLeft,int nextTarget) {}
    private final Trip trip;
    private final List<Integer> targets;
    private final Set<Integer> visited=new LinkedHashSet<>();
    private final double[] distances;
    private double along;
    private int missed;
    private long lastTime=-1,firstTime=-1;
    private int observing;
    private P first;
    private int onRoadCount;
    private final double length;
    private final Map<Integer,Double> lastCrossing=new LinkedHashMap<>();
    private final Coverage progress;

    public Guidance(Trip route,List<Integer> targets,Collection<Integer> done) {
        this(route,targets,done,new Coverage(targets));
    }
    public Guidance(Trip route,List<Integer> targets,Collection<Integer> done,Coverage progress) {
        this.progress=progress;
        this.trip=route;this.targets=new ArrayList<>(targets);
        this.visited.addAll(done);
        if(route.line().size()<2||route.turns().isEmpty()) throw new IllegalArgumentException("Empty directions");
        distances=new double[route.line().size()];
        for(int i=1;i<distances.length;i++) distances[i]=distances[i-1]+route.line().get(i-1).distance(route.line().get(i));
        length=distances[distances.length-1];
        if(length<1) throw new IllegalArgumentException("Empty path");
        for(double m=0;m<length;m+=18) {
            var p=at(m);
            if(this.targets.contains(p.key()) && margin(p.key(),p)>20) lastCrossing.put(p.key(),m);
        }
    }
    public List<Integer> pending() {
        List<Integer> pending=new ArrayList<>(targets);
        pending.removeAll(visited);return pending;
    }
    public Set<Integer> visited() { return Collections.unmodifiableSet(new LinkedHashSet<>(visited)); }
    public double total() { return length; }
    public double uniqueMetres() { return Coverage.sum(progress.totals()); }
    // Use the matched part of the route, never an extrapolated line between GPS fixes.
    private void extend(double to,boolean count) {
        if(to<=along) return;
        if(count) {
            List<P> piece=new ArrayList<>();
            piece.add(at(along));
            for(int i=segment(along);i<distances.length && distances[i]<to;i++) piece.add(trip.line().get(i));
            piece.add(at(to));
            progress.add(piece);
        }
        along=to;
    }
    private int segment(double x) {
        int index=Arrays.binarySearch(distances,Math.max(0,x));
        return Math.max(1,Math.min(distances.length-1,index<0?-index-1:index));
    }
    public P at(double x) {
        int i=segment(x);
        return trip.line().get(i-1).toward(trip.line().get(i),clamp((x-distances[i-1])/Math.max(.01,distances[i]-distances[i-1])));
    }

    private void mark(P p,double uncertainty,long ms) {
        int key=p.key();
        if(!targets.contains(key)||visited.contains(key)||margin(key,p)<Math.max(18,uncertainty+5)) {
            first=null; return;
        }
        if(first==null||key!=observing||ms-firstTime>60000) { observing=key;first=p;firstTime=ms;return; }
        if(ms-firstTime>=2000 && first.distance(p)>=Math.max(45,uncertainty*2.5)) {visited.add(key);first=null;}
    }
    public Frame update(Fix fix) {
        if(fix.elapsedMs<=lastTime || !(fix.accuracy>0&&fix.accuracy<=45)) return null;
        double seconds=lastTime<0?1:(fix.elapsedMs-lastTime)/1000.;
        if(seconds>10) {missed=0;first=null;}
        lastTime=fix.elapsedMs;
        double maxAhead=along+Math.min(2500,Math.max(150,seconds*46+70));
        double best=Double.POSITIVE_INFINITY,offset=Double.POSITIVE_INFINITY,bestAlong=along;
        for(int i=segment(along-45);i<distances.length && distances[i-1]<=maxAhead;i++) {
            P a=trip.line().get(i-1),b=trip.line().get(i);
            double t=fix.at.projection(a,b);
            double d=distances[i-1]+t*(distances[i]-distances[i-1]);
            if(d<along-45||d>maxAhead) continue;
            double gap=fix.at.distance(a.toward(b,t));
            double heading=fix.heading>=0&&fix.speed>=3?angle(fix.heading,a.bearing(b))*.24:0;
            double score=gap+heading+Math.max(0,d-along-55)*.12;
            if(score<best) {best=score;offset=gap;bestAlong=d;}
        }
        boolean missedRoad=offset>Math.max(42,fix.accuracy*1.75);
        if(missedRoad) {
            missed++;onRoadCount=0;first=null;
        } else {
            extend(bestAlong,onRoadCount>=1 && seconds<=10 && missed==0);
            onRoadCount++;missed=0;
            mark(fix.at,fix.accuracy,fix.elapsedMs);
        }
        return frame(missedRoad?fix.at:at(along),missedRoad,missed>=3);
    }
    public Frame rehearsal(double metres) {
        double previous=along;
        extend(Math.min(length,metres),true);
        for(double m=previous;m<along;m+=12) {
            var p=at(m);
            if(targets.contains(p.key())&&margin(p.key(),p)>15) visited.add(p.key());
        }
        onRoadCount=3;
        return frame(at(along),false,false);
    }
    private Frame frame(P pos,boolean off,boolean deviation) {
        double left=Math.max(0,length-along);
        Turn next=trip.turns().get(trip.turns().size()-1);
        Turn prior=trip.turns().get(0);
        double scale=length/trip.meters();
        for(Turn t:trip.turns()) {
            if(t.at()*scale>along+7) {next=t;break;}
            prior=t;
        }
        double fraction=clamp((along-prior.at()*scale)/Math.max(1,(next.at()-prior.at())*scale));
        int elapsed=(int)(prior.elapsedSec()+(next.elapsedSec()-prior.elapsedSec())*fraction);
        int secondsLeft=(int)Math.max(0,trip.seconds()-elapsed);
        int upcoming=0;
        boolean skipped=false;
        for(var crossing:lastCrossing.entrySet()) {
            if(visited.contains(crossing.getKey())) continue;
            if(upcoming==0) upcoming=crossing.getKey();
            if(along>crossing.getValue()+100) skipped=true;
        }
        boolean atEnd=!off&&onRoadCount>=2&&left<28&&pos.distance(trip.line().get(trip.line().size()-1))<32;
        boolean done=atEnd && visited.containsAll(targets);
        return new Frame(pos,along,left,Math.max(0,next.at()*scale-along),next,visited(),off,
                deviation||(!off&&onRoadCount>=2&&skipped)||(atEnd&&!done),done,secondsLeft,upcoming);
    }
}
