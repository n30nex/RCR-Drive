package org.canadaverse.rcr;

import java.util.*;
import java.util.concurrent.CancellationException;
import static org.canadaverse.rcr.Geo.*;
import static org.canadaverse.rcr.Roads.*;

/** A planner instance belongs to a single private request. There is no persistent route cache. */
public final class Planner {
    public static final int MAX=20;
    public record Plan(Trip trip, List<P> vias, Map<Integer,Double> coverage, List<Integer> order) {
        public double unique() { return Coverage.sum(coverage); }
    }
    public record Options(Plan direct, Plan more) {}
    private record Pair(P from,P to) {}
    private record Insert(P point,P second,int at,double score) {}
    private record Splice(P a,P b,P candidate) {}
    private final Roads roads;
    private final Game.Board board;
    private final Density model;
    private Density density;
    private final Map<Integer,List<Via>> ranked=new HashMap<>();
    private Roads.Comparison routes;
    private final Map<Pair,Trip> legs=new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<Pair,Trip> e) { return size()>480; }
    };
    public Planner(Roads roads,Game.Board board) { this(roads,board,Density.EMPTY); }
    public Planner(Roads roads,Game.Board board,Density density) {
        this.roads=roads; this.board=board; this.model=density;this.density=density;
    }
    private List<Via> options(int cell) {
        if(density.zones(cell).isEmpty()) return roads.points(cell);
        return ranked.computeIfAbsent(cell,k->{
            var candidates=new ArrayList<>(roads.points(k));
            candidates.sort(Comparator.comparingDouble((Via v)->density.strength(Density.id(v.point()))).reversed());
            return candidates;
        });
    }
    private void check() { if(Thread.currentThread().isInterrupted()) throw new CancellationException(); }

    private Trip leg(P a,P b) {
        check();
        if(a.distance(b)<1) return new Trip(Arrays.asList(a,b),Collections.emptyList(),0,0);
        Pair key=new Pair(a,b);
        if(!legs.containsKey(key)) legs.put(key,routes.leg(a,b));
        return legs.get(key);
    }
    private int time(P a,P b) {
        Trip t=leg(a,b);
        return t==null ? StopOrder.INF : t.seconds();
    }

    public Options plan(P start,P end,List<Integer> selection,int extraMinutes) {
        return plan(start,end,selection,extraMinutes,null);
    }
    public Options plan(P start,P end,List<Integer> selection,int extraMinutes,
                        java.util.function.Consumer<Plan> quick) {
        if(selection.isEmpty()) throw new NoRoute("Pick a square first.");
        if(selection.size()>MAX) throw new NoRoute("Use up to "+MAX+" squares in one drive.");
        if(extraMinutes<0 || extraMinutes>120) throw new IllegalArgumentException("Invalid detour limit");
        Set<Integer> keys=new LinkedHashSet<>(selection);
        List<P> seeds=new ArrayList<>();
        seeds.add(start);
        for(int k:keys) {
            var candidates=roads.points(k);
            if(candidates.isEmpty()) throw new NoRoute("No mapped through road in "+code(k)+". Change the selection.");
            P point=candidates.get(0).point();
            // A selection at the start must still result in a meaningful drive.
            if(point.distance(start)<160 || point.distance(end)<160) {
                for(var pick:candidates) if(pick.point().distance(start)>300 && pick.point().distance(end)>300) {
                    point=pick.point(); break;
                }
            }
            seeds.add(point);
        }
        seeds.add(end);
        check();
        legs.clear();
        routes=roads.new Comparison(start,end,keys);
        int n=seeds.size();
        int[][] times=new int[n][n];
        for(int i=0;i<n-1;i++) for(int j=1;j<n;j++) if(i!=j)
            times[i][j]=time(seeds.get(i),seeds.get(j));

        List<P> via=new ArrayList<>();
        for(int index:StopOrder.solve(times)) via.add(seeds.get(index));
        // Mid-edge anchors protect actual turn restrictions at intersections. Avoid immediate
        // reversals around those anchors instead of asking a driver to stop or turn at a pin.
        for(int i=1;i<via.size()-1;i++) {
            P p=via.get(i),a=via.get(i-1),b=via.get(i+1);
            if(reverses(leg(a,p),leg(p,b))) {
                int best=StopOrder.INF;
                for(Via v:roads.points(p.key())) {
                    P q=v.point();
                    if(a.distance(q)<90||b.distance(q)<90) continue;
                    int t=time(a,q)+time(q,b);
                    if(t<best&&!reverses(leg(a,q),leg(q,b))) { via.set(i,q);best=t; }
                }
            }
        }
        var direct=finalizePlan(via,keys);
        if(direct==null) direct=repair(via,keys);
        if(direct==null) throw new NoRoute("No verified through route. Pick a different start or set of squares.");
        if(quick!=null) quick.accept(direct);
        if(extraMinutes==0) return new Options(direct,null);

        // One early hot-zone choice can strand all the remaining insertions. Also
        // try an independent ordering, reusing the same turn-aware leg cache.
        var rich=expand(direct,new ArrayList<>(via),keys,extraMinutes);
        if(model.size()==0 || (keys.size()>10 && rich.more()!=null &&
            rich.more().trip.seconds()>=direct.trip.seconds()+extraMinutes*45)) return rich;
        check();
        density=model.fallback();
        ranked.clear();
        Options other;
        try { other=expand(direct,new ArrayList<>(via),keys,extraMinutes); }
        finally { density=model;ranked.clear(); }
        if(other.more()==null) return rich;
        if(rich.more()==null) return other;
        return merit(other.more())>merit(rich.more()) ? other : rich;
    }
    private double merit(Plan p) {
        var stats=model.stats(p);
        double benefit=0;
        for(var e:p.coverage.entrySet()){
            double factor=board==null?1:board.weight(e.getKey());
            benefit+=factor*(e.getValue()+stats.get(e.getKey()).weighted());
        }
        return benefit-.12*p.trip.meters()-2.1*p.trip.seconds();
    }
    private Options expand(Plan direct,List<P> via,Set<Integer> keys,int extraMinutes) {
        // Rank each splice against the *rest* of the route. A road shared by two
        // legs must not disappear from coverage just because one leg is replaced.
        int limit=direct.trip.seconds()+60*extraMinutes;
        List<List<P>> revisions=new ArrayList<>();
        Set<P> considered=new HashSet<>(via);
        var segments=new HashMap<Pair,Coverage>();
        var alternate=new HashMap<Splice,Coverage>();
        var testedPairs=new HashSet<Pair>();
        for(int iteration=0;iteration<Math.min(keys.size()*3+3,22);iteration++) {
            check();
            int spent=0;
            var current=new Coverage(keys);
            var pieces=new ArrayList<Coverage>();
            for(int i=1;i<via.size();i++) {
                var a=via.get(i-1);var b=via.get(i);
                var t=leg(a,b);
                if(t==null) throw new NoRoute("Road link unavailable.");
                var piece=segments.computeIfAbsent(new Pair(a,b), key->{
                    var c=new Coverage(keys);c.add(t.line());return c;
                });
                pieces.add(piece);
                current.merge(piece);
                spent+=t.seconds();
            }
            if(spent>limit) break;
            var totals=current.totals();
            var used=new HashMap<Integer,Integer>();
            for(int i=1;i<via.size()-1;i++) used.merge(via.get(i).key(),1,Integer::sum);
            Insert winner=null;
            for(int at=1;at<via.size();at++) {
                P a=via.get(at-1),b=via.get(at);
                Trip old=leg(a,b);
                var cells=new LinkedHashSet<Integer>();
                if(at>1) cells.add(a.key());
                if(at+1<via.size()) cells.add(b.key());
                Coverage rest=null;
                for(int k:cells) {
                    if(used.get(k)>=5) continue;
                    var candidates=options(k);
                    int step=keys.size()>10?3:1;
                    for(int c=0;c<candidates.size();c+=step) {
                        P p=candidates.get(c).point();
                        if(considered.contains(p) || p.distance(a)<140 || p.distance(b)<140) continue;
                        Trip l=leg(a,p);
                        if(l==null || (at>1 && reverses(leg(via.get(at-2),a),l))) continue;
                        Trip r=leg(p,b);
                        if(reverses(l,r) || (at+1<via.size() && reverses(r,leg(b,via.get(at+1))))) continue;
                        int extra=l.seconds()+r.seconds()-old.seconds();
                        if(spent+extra>limit || l.meters()+r.meters()>old.meters()+6000) continue;
                        var option=alternate.computeIfAbsent(new Splice(a,b,p), choice->{
                            var path=new Coverage(keys);path.add(l.line());path.add(r.line());return path;
                        });
                        if(current.extra(option,k)<110) continue;
                        if(rest==null) {
                            rest=new Coverage(keys);
                            for(int j=0;j<pieces.size();j++) if(j!=at-1) rest.merge(pieces.get(j));
                        }
                        double score=benefit(totals,rest,pieces.get(at-1),option,k,extra,
                            l.meters()+r.meters()-old.meters());
                        if(score>0 && (winner==null || score>winner.score)) winner=new Insert(p,null,at,score);
                    }
                }
            }
            if(winner==null && limit-spent>=90 && keys.size()<=10)
                winner=connect(via,pieces,totals,used,considered,testedPairs,limit-spent);
            if(winner==null) break;
            if(winner.second!=null) {
                via.add(winner.at,winner.second);
                considered.add(winner.second);
            }
            via.add(winner.at,winner.point);
            considered.add(winner.point);
            revisions.add(new ArrayList<>(via));
        }
        for(int i=revisions.size()-1;i>=0;i--) {
            Plan more=finalizePlan(revisions.get(i),keys);
            if(more!=null && more.trip.seconds()<=limit && more.unique()>direct.unique()+100)
                return new Options(direct,more);
        }
        // One awkward insertion can invalidate every longer route. Limit the
        // number of repairs on phones, including shorter options if needed.
        int count=revisions.size();
        int step=Math.max(1,(count+3)/4);
        for(int i=count-1;i>=0;i-=step) {
            Plan fixed=repair(new ArrayList<>(revisions.get(i)),keys);
            if(fixed!=null && fixed.trip.seconds()<=limit && fixed.unique()>direct.unique()+100)
                return new Options(direct,fixed);
        }
        return new Options(direct,null);
    }

    // Keep all unpassed through points, including extra streets in a square that was
    // already credited. Use leg distances, not the nearest vertex on a self-crossing loop.
    public Plan resume(Plan previous,P here,P goal,List<Integer> pending,Guidance.Frame frame,int extraMinutes) {
        var old=previous.trip;
        var stops=old.viaMeters();
        double progress=frame.along()/Math.max(1,frame.along()+frame.remaining());
        P matched=old.line().get(0);
        double travelled=0;
        for(int i=1;i<old.line().size();i++) {
            P a=old.line().get(i-1),b=old.line().get(i);
            double length=a.distance(b);
            if(travelled+length>=frame.along() || i==old.line().size()-1) {
                matched=a.toward(b,clamp((frame.along()-travelled)/Math.max(.01,length)));
                break;
            }
            travelled+=length;
        }
        if(here.distance(matched)<1100 && stops.size()==previous.vias.size()-2) {
            var tail=new ArrayList<P>();
            tail.add(here);
            for(int i=0;i<stops.size();i++) {
                P pin=previous.vias.get(i+1);
                if(stops.get(i)>progress*old.meters()+10 && pin.distance(here)>30) tail.add(pin);
            }
            tail.add(goal);
            var required=new LinkedHashSet<>(pending);
            for(int skip=0;skip<3 && tail.size()>=2;skip++) {
                var candidate=finalizePlan(tail,required);
                if(candidate!=null && candidate.trip.seconds()<=frame.secondsLeft()+360) return candidate;
                // Drop an inconvenient shaping point only if every pending square is
                // still covered by the actual road geometry of the replacement.
                if(tail.size()==2) break;
                tail.remove(1);
            }
        }
        if(pending.isEmpty()) {
            var via=Arrays.asList(here,goal);
            var trip=selectRoute(via);
            if(trip==null || backtracks(trip) || trip.meters()<1) throw new NoRoute("No route to finish");
            return new Plan(trip,via,Collections.emptyMap(),Collections.emptyList());
        }
        // For a large deviation recompute the order. Do not reset the whole allowance
        // after each missed turn, or extend a nearly finished drive by another 40 min.
        int allowance=(int)Math.round(extraMinutes*(1-progress));
        Options updated=plan(here,goal,pending,allowance);
        return updated.more==null ? updated.direct : updated.more;
    }

    private double benefit(Map<Integer,Double> totals,Coverage rest,Coverage old,Coverage option,
                           int target,int extra,double extraMeters) {
        double value=0,gain=0;
        for(var item:totals.entrySet()) {
            int cell=item.getKey();
            double delta=rest.extra(option,cell)-rest.extra(old,cell);
            double prior=item.getValue();
            if(delta < -Math.max(100,prior*.09) || (cell==target && delta<110)) return 0;
            double importance=board==null?1:board.weight(cell);
            gain+=delta;
            double hot=rest.extraHeat(option,cell,density)-rest.extraHeat(old,cell,density);
            value+=importance*(delta+hot)/(1+prior/3000);
        }
        if(gain<140 || gain<extraMeters*.28 || value<=0) return 0;
        return value/(Math.max(0,extra)+75+Math.max(0,extraMeters)/36);
    }

    // On a sparse grid, either intermediate point alone can send a car back
    // down the street it just used. Try a bounded number of two-road crossings.
    private Insert connect(List<P> via,List<Coverage> pieces,Map<Integer,Double> totals,
                           Map<Integer,Integer> used,Set<P> considered,Set<Pair> queries,int remaining) {
        Insert best=null;
        for(int at=1;at<via.size();at++) {
            P a=via.get(at-1),b=via.get(at);
            var options=new LinkedHashSet<P>();
            for(int side=0;side<=1;side++) {
                if(side==0 && at==1 || side==1 && at==via.size()-1) continue;
                int cell=(side==0?a:b).key();
                if(used.get(cell)>=4) continue;
                int found=0;
                for(var v:options(cell)) {
                    P p=v.point();
                    if(considered.contains(p) || a.distance(p)<200 || b.distance(p)<200) continue;
                    if(options.add(p) && ++found>=5) break;
                }
            }
            if(options.size()<2) continue;
            Trip old=leg(a,b);
            Coverage rest=null;
            int count=0;
            for(P p:options) {
                var l=leg(a,p);
                if(l==null || (at>1&&reverses(leg(via.get(at-2),a),l))) continue;
                for(P q:options) {
                    if(p.distance(q)<300 || count>=10) continue;
                    var r=leg(q,b);
                    if(r==null || (at+1<via.size() && reverses(r,leg(b,via.get(at+1))))) continue;
                    if(l.meters()+r.meters()+p.distance(q)>old.meters()+6300 ||
                       l.seconds()+r.seconds()+p.distance(q)/27>old.seconds()+remaining) continue;
                    Pair pair=new Pair(p,q);
                    if(!queries.contains(pair)&&queries.size()>=90)continue;
                    count++;queries.add(pair);
                    Trip bridge=leg(p,q);
                    if(reverses(l,bridge) || reverses(bridge,r)) continue;
                    int extra=l.seconds()+bridge.seconds()+r.seconds()-old.seconds();
                    double travel=l.meters()+bridge.meters()+r.meters()-old.meters();
                    if(extra>remaining || travel>6300) continue;
                    if(rest==null) {
                        rest=new Coverage(totals.keySet());
                        for(int j=0;j<pieces.size();j++) if(j!=at-1) rest.merge(pieces.get(j));
                    }
                    var option=new Coverage(totals.keySet());
                    option.add(l.line());option.add(bridge.line());option.add(r.line());
                    double score=benefit(totals,rest,pieces.get(at-1),option,p.key(),extra,travel);
                    if(score>0 && (best==null || score>best.score))best=new Insert(p,q,at,score);
                }
            }
        }
        return best;
    }

    private boolean reverses(Trip left,Trip right) {
        if(left==null || right==null || left.line().size()<2 || right.line().size()<2) return true;
        var a=left.line();var b=right.line();
        int n=a.size();
        return angle(a.get(n-2).bearing(a.get(n-1)),b.get(0).bearing(b.get(1)))>145;
    }

    // When an approach requires a reversal, move the anchor to a different
    // through road in the same mandatory square. Bound work on older phones.
    private Plan repair(List<P> via,Set<Integer> keys) {
        int attempts=0;
        for(int round=0;round<4;round++) {
            var trial=selectRoute(via);
            if(trial==null) return null;
            var problems=problemPoints(trial);
            if(problems.isEmpty()) return verify(via,keys,trial);
            var order=new ArrayList<Integer>();
            for(int i=1;i<via.size()-1;i++)order.add(i);
            P issue=problems.get(0);
            order.sort(Comparator.comparingDouble(i->issue.distance(via.get(i))));
            List<List<P>> choices=new ArrayList<>();
            for(int i:order.subList(0,Math.min(order.size(),3))) {
                P before=via.get(i-1),current=via.get(i),after=via.get(i+1);
                var options=new ArrayList<P>();
                for(Via v:roads.points(current.key())) {
                    P p=v.point();
                    if(via.contains(p) || before.distance(p)<90 || after.distance(p)<90) continue;
                    if(reverses(leg(before,p),leg(p,after))) continue;
                    options.add(p);
                }
                options.sort(Comparator.comparingInt(p->time(before,p)+time(p,after)));
                for(P p:options.subList(0,Math.min(options.size(),6))) {
                    var changed=new ArrayList<>(via);
                    changed.set(i,p);
                    choices.add(changed);
                }
                for(int swap:new int[]{i-1,i+1}) if(swap>0 && swap<via.size()-1) {
                    var changed=new ArrayList<>(via);
                    Collections.swap(changed,swap,i);
                    choices.add(changed);
                }
            }
            if(via.size()>3) {
                var changed=new ArrayList<>(via);
                Collections.reverse(changed.subList(1,changed.size()-1));
                choices.add(changed);
            }
            boolean improved=false;
            for(var candidate:choices) {
                check();
                if(++attempts>34)return null;
                var route=selectRoute(candidate);
                if(route==null || route.seconds()>trial.seconds()+1200) continue;
                int problemsLeft=problemPoints(route).size();
                if(problemsLeft>=problems.size()) continue;
                if(problemsLeft==0) {
                    var ready=verify(candidate,keys,route);
                    if(ready==null)continue;
                    via.clear();via.addAll(candidate);
                    return ready;
                }
                via.clear();via.addAll(candidate);
                improved=true;
                break;
            }
            if(!improved) return null;
        }
        return null;
    }

    static boolean backtracks(Trip trip) { return !problemPoints(trip).isEmpty(); }

    private static List<P> problemPoints(Trip trip) {
        var problems=new ArrayList<P>();
        for(var turn:trip.turns()) {
            switch(turn.sign()) {
                case com.graphhopper.util.Instruction.U_TURN_LEFT:
                case com.graphhopper.util.Instruction.U_TURN_RIGHT:
                case com.graphhopper.util.Instruction.U_TURN_UNKNOWN:
                    double position=0;
                    for(int i=1;i<trip.line().size();i++) {
                        P a=trip.line().get(i-1),b=trip.line().get(i);
                        position+=a.distance(b);
                        if(position>=turn.at()){problems.add(b);break;}
                    }
            }
        }
        P last=null,vertex=null;
        for(P p:trip.line()) {
            if(vertex!=null && vertex.distance(p)<1) continue;
            if(last!=null && angle(last.bearing(vertex),vertex.bearing(p))>167)problems.add(vertex);
            last=vertex;vertex=p;
        }
        return problems;
    }

    private Trip selectRoute(List<P> via) {
        check();
        var normal=roads.calculate(via,true,false);
        if(normal==null || !backtracks(normal))return normal;
        var through=roads.calculate(via,true,true);
        if(through!=null && problemPoints(through).size()<problemPoints(normal).size() &&
           through.seconds()<normal.seconds()+1200) return through;
        return normal;
    }
    private Plan finalizePlan(List<P> via,Set<Integer> keys) {
        var trip=selectRoute(via);
        if(trip==null||backtracks(trip)) return null;
        return verify(via,keys,trip);
    }
    private Plan verify(List<P> via,Set<Integer> keys,Trip trip) {
        if(trip.meters()<100||trip.line().size()<2) return null;
        var unique=new Coverage(keys);unique.add(trip.line());
        var totals=unique.totals();
        var order=new LinkedHashSet<Integer>();
        for(P p:trip.line()) if(keys.contains(p.key()) && margin(p.key(),p)>=25) order.add(p.key());
        if(order.size()!=keys.size()) return null;
        for(double meters:totals.values()) if(meters<60) return null;
        return new Plan(trip, Collections.unmodifiableList(new ArrayList<>(via)), totals,
            Collections.unmodifiableList(new ArrayList<>(order)));
    }
}
