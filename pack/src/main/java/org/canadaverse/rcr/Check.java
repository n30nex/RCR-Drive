package org.canadaverse.rcr;
import java.nio.file.*;
import static org.canadaverse.rcr.Geo.*;
import java.util.*;
public final class Check {
    // Drive the actual road geometry on a virtual clock. A skipped check-in would otherwise
    // cause a driver to get all the way home before learning that a stop was missed.
    static void replay(Planner.Plan plan,List<Integer> keys) {
        var trip=plan.trip();
        Guidance driver=new Guidance(trip,keys,List.of());
        double length=driver.total();
        int updates=(int)Math.ceil(length/13.0);
        long when=0;
        Guidance.Frame frame=null;
        Random noise=new Random(71);
        int uturns=0;
        for(int i=0;i<=updates+1;i++) {
            when+=1000;
            double here=Math.min(length,i*13.);
            P point=driver.at(here);
            P fix=new P(point.lat()+(noise.nextDouble()-.5)*6/LAT,
                point.lon()+(noise.nextDouble()-.5)*6/longitudeScale(point.lat()));
            double heading=point.bearing(driver.at(here+6));
            frame=driver.update(new Guidance.Fix(fix,when,7,13,heading));
            if(frame==null||frame.reroute()) throw new AssertionError("False reroute at "+Math.round(here)+" m. Remaining: "+driver.pending());
            if(frame.finished()) {
                if(here<length-50) throw new AssertionError("Arrived early at "+Math.round(here));
                break;
            }
        }
        if(frame==null || !frame.finished() || !driver.visited().containsAll(keys))
            throw new AssertionError("Not finished; missing "+driver.pending());
        var sim=new Guidance(trip,keys,List.of());
        if(!sim.rehearsal(length+10).finished()) throw new AssertionError("Skipped rehearsal check-in");
        for(int i=1;i<trip.line().size()-1;i++){
            P p=trip.line().get(i-1),q=trip.line().get(i),r=trip.line().get(i+1);
            if(p.distance(q)>1 && q.distance(r)>1 && angle(p.bearing(q),q.bearing(r))>167) {
                P closest=plan.vias().stream().min(Comparator.comparingDouble(q::distance)).orElseThrow();
                System.out.println("Backtrack in "+code(q.key())+", via "+plan.vias().indexOf(closest)+" at "+Math.round(q.distance(closest))+" m, turn "+Math.round(angle(p.bearing(q),q.bearing(r)))+" deg");
                uturns++;
            }
        }
        if(uturns!=0 || Planner.backtracks(trip)) throw new AssertionError("U-turn in a drive-through route");
        System.out.println("GPS replay: "+driver.visited().size()+"/"+keys.size()+"; abrupt reversals: "+uturns);
    }

    private static void inspectRoads(Path region) {
        var stats=new LinkedHashMap<Integer,Double>();
        var streets=new LinkedHashMap<Integer,Set<String>>();
        var hopper=RoadGraph.open(region.resolve("graph").toString());
        try {
            var access=hopper.getEncodingManager().getEncoder("car").getAccessEnc();
            var road=hopper.getEncodingManager().getEnumEncodedValue("road_class",com.graphhopper.routing.ev.RoadClass.class);
            var edge=hopper.getGraphHopperStorage().getAllEdges();
            while(edge.next()) {
                if(!edge.get(access)&&!edge.getReverse(access)) continue;
                if(edge.get(road)==com.graphhopper.routing.ev.RoadClass.MOTORWAY) continue;
                var line=edge.fetchWayGeometry(com.graphhopper.util.FetchMode.ALL);
                for(int j=1;j<line.size();j++) {
                    var a=new P(line.getLat(j-1),line.getLon(j-1));
                    var b=new P(line.getLat(j),line.getLon(j));
                    for(int id:Cambridge.EIGHT) {
                        if(Math.abs(a.lat()-center(id).lat())>.07 && Math.abs(b.lat()-center(id).lat())>.07)continue;
                        double d=clipped(a,b,id);
                        if(d>0) {
                            stats.merge(id,d,Double::sum);
                            if(!edge.getName().isEmpty())streets.computeIfAbsent(id,k->new TreeSet<>()).add(edge.getName());
                        }
                    }
                }
            }
        } finally { hopper.close(); }
        for(int id:Cambridge.EIGHT) {
            Set<String> list=streets.getOrDefault(id,Collections.emptySet());
            System.out.println(code(id)+": "+Math.round(stats.getOrDefault(id,0.))+" m, "+list.size()+" named roads"+(list.size()<10?": "+list:""));
        }
    }

    private static void regional(Roads roads,Game.Board board,Path region,boolean ayr) throws Exception {
        Map<String,P> towns=new LinkedHashMap<>();
        for(var raw:com.google.gson.JsonParser.parseString(Files.readString(region.resolve("places.json"))).getAsJsonArray()) {
            var p=raw.getAsJsonArray();
            if(!p.get(3).getAsString().equals("neighbourhood"))
                towns.put(p.get(0).getAsString(),new P(p.get(1).getAsDouble(),p.get(2).getAsDouble()));
        }
        int tested=0,errors=0;
        for(String name:List.of("Cambridge","Guelph","Brantford","Hamilton","Kitchener","Waterloo","Ayr","Paris","Delhi","Milton","Kitchener 20")) {
            if(ayr && !"Ayr".equals(name)) continue;
            var at=towns.get(name.replace(" 20",""));
            if(at==null) { System.out.println("Not in pack: "+name);continue; }
            var near=roads.cells().stream().sorted(Comparator.comparingDouble(k->center(k).distance(at))).limit(23).toList();
            var start=roads.points(near.get(0)).get(0).point();
            int count=name.endsWith("20")?20:4;
            var ids=new ArrayList<>(near.subList(1,count+1));
            Collections.reverse(ids);
            System.out.print(name+" "+count+" ");
            try {
                var result=new Planner(roads,board).plan(start,start,ids,10);
                for(var plan:Arrays.asList(result.direct(),result.more())) {
                    if(plan==null) continue;
                    if(plan.order().size()!=count||!plan.order().containsAll(ids))throw new AssertionError("Unplanned cell");
                    if(plan.trip().seconds()>result.direct().trip().seconds()+600)throw new AssertionError("Time overrun");
                    if(ayr) {
                        System.out.println("Anchors: "+plan.vias().stream().map(pt->code(pt.key())+" "+roads.points(pt.key()).stream().filter(v->v.point().equals(pt)).map(Roads.Via::street).findFirst().orElse("start")).toList());
                        System.out.println("Turn words: "+plan.trip().turns().stream().map(t->t.words()).toList());
                    }
                    replay(plan,ids);tested++;
                }
            } catch(RuntimeException|AssertionError e) {
                System.out.println("Case failed: "+e.getClass().getSimpleName()+": "+e.getMessage());
                errors++;
            }
        }
        System.out.println(tested+" plans replayed, "+errors+" failed scenarios");
        if(errors>0 || tested<(ayr?1:12))throw new AssertionError("Regional test");
    }
    static void recover(Roads roads,Game.Board board) {
        P home=Cambridge.HESPELER;
        var chosen=Cambridge.EIGHT;
        var before=new Planner(roads,board).plan(home,home,chosen,20);
        var full=before.more();
        if(full==null) throw new AssertionError("No distinct street alternative to test");
        if(full.trip().viaMeters().size()!=full.vias().size()-2)
            throw new AssertionError("Missing trip anchors: "+full.trip().viaMeters().size()+" expected "+(full.vias().size()-2));
        for(double position:new double[]{0,.17,.57,.94,-1}) {
            var guide=new Guidance(full.trip(),chosen,List.of());
            var frame=guide.rehearsal(guide.total()*Math.max(0,position));
            var at=frame.position();
            P away=position<0?Cambridge.GALT:roads.points(at.key()).stream().map(Roads.Via::point)
                .filter(q->q.distance(at)>130).min(Comparator.comparingDouble(at::distance)).orElseThrow();
            List<Integer> pending=guide.pending();
            var next=new Planner(roads,board).resume(full,away,home,pending,frame,20);
            if(!next.order().containsAll(pending)||!next.vias().get(0).equals(away)
                    ||!next.vias().get(next.vias().size()-1).equals(home))throw new AssertionError("Failed to keep return point");
            if(position==0 && next.unique()<before.direct().unique()+1000) throw new AssertionError("Lost all detours");
            if(position==.17 && next.vias().contains(full.vias().get(1)))throw new AssertionError("Returned to an earlier through point");
            if(position<0) {
                var direct=new Planner(roads,board).plan(away,home,pending,0).direct();
                if(next.trip().seconds()>direct.trip().seconds()+1200 || next.unique()<direct.unique()+500)
                    throw new AssertionError("Bad long-distance replan");
            }
            replay(next,pending);
            System.out.printf(Locale.ROOT,"Resume %.2f remaining %d; %d anchors, %.1f km in targets, %.1f min%n",
                position,pending.size(),next.vias().size()-2,next.unique()/1000.,next.trip().seconds()/60.);
        }
    }
    public static void main(String[] args) throws Exception {
        if(args.length>2&&"roads".equals(args[2])) {inspectRoads(Path.of(args[0]));return;}
        var assets=Path.of(args[1]);
        Game.Board board=null;
        var now=assets.resolve("team.json");
        var history=assets.resolve("history.json");
        if(Files.exists(now) || Files.exists(history)){
            board=Game.read(Files.readString(now),Files.readString(history));
            if(board.historyStart()==0) throw new AssertionError("Feed mismatch");
            System.out.println("Owners "+board.owners().size()+"; history "+board.history().size()+"; daily "+board.dayValid());
        } else {
            System.out.println("Offline replay: bundled map without a grid seed");
        }
        try(Roads roads=new Roads(Path.of(args[0]).toFile())) {
            for(int k:Cambridge.EIGHT) System.out.println(code(k)+" "+roads.points(k).size()+" "+(board==null?"":board.owners().get(k)));
            var start=Cambridge.HESPELER;
            if(args.length>2&&("regional".equals(args[2]) || "ayr".equals(args[2]))) {
                regional(roads,board,Path.of(args[0]),"ayr".equals(args[2]));return;
            }
            if(args.length>2 && "resume".equals(args[2])) { recover(roads,board);return; }
            if(args.length>2 && "budgets".equals(args[2])) {
                for(int budget:new int[]{10,20,40}){
                    var versions=new ArrayList<Planner.Plan>();
                    var options=new Planner(roads,board).plan(start,start,Cambridge.EIGHT,budget,versions::add);
                    if(versions.size()!=1||options.direct()!=versions.get(0)) throw new AssertionError("No early result");
                    var more=options.more();
                    if(more==null) throw new AssertionError("No coverage alternative at +"+budget+" min");
                    if(more.trip().seconds()>options.direct().trip().seconds()+60*budget)
                        throw new AssertionError("Road time beyond allowance");
                    replay(more,Cambridge.EIGHT);
                    System.out.println("+"+budget+" min: "+more.trip().seconds()+"s; distinct "+
                        Cambridge.EIGHT.stream().map(k->Math.round(more.coverage().get(k))).toList());
                }
                return;
            }
            for(int test=0;test<(args.length>2?1:3);test++) {
                var end=test==1?Cambridge.GALT:start;
                var keys=test==2?Cambridge.EIGHT.subList(0,1):Cambridge.EIGHT;
                long time=System.nanoTime();
                var plans=new Planner(roads,board).plan(start,end,keys,20);
                System.out.println("Computed in "+((System.nanoTime()-time)/1000000)+" ms");
                for(var plan:Arrays.asList(plans.direct(),plans.more())) {
                    if(plan==null) { System.out.println("No detour");continue; }
                    var trip=plan.trip();
                    replay(plan,keys);
                    if(plan!=plans.direct() && (plan.unique()<plans.direct().unique()+99 ||
                       plan.trip().seconds()>plans.direct().trip().seconds()+1200))
                        throw new AssertionError("Coverage plan broke time or distance guarantee");
                    System.out.printf(Locale.ROOT,"%.1f km / %.1f min, %.1f distinct km, %d turns; %d of %d; via %d%n",
                        trip.meters()/1000.,trip.seconds()/60.,plan.unique()/1000.,trip.turns().size(),plan.order().size(),keys.size(),plan.vias().size());
                    if(trip.line().get(0).distance(start)>50||trip.line().get(trip.line().size()-1).distance(end)>50||
                       !plan.order().containsAll(keys)) throw new AssertionError("Route lost a target");
                    if(test==0) {
                        System.out.println("Per-square metres "+keys.stream().map(k->Math.round(plan.coverage().get(k))).toList());
                        System.out.println("Via "+plan.vias().stream().map(pt->roads.points(pt.key()).stream().filter(v->v.point().equals(pt)).map(Roads.Via::street).findFirst().orElse("origin")).toList());
                        if(trip.turns().isEmpty()) throw new AssertionError("Missing navigation");
                        System.out.println("Reversals "+trip.turns().stream().filter(t->t.words().toLowerCase().contains("u-turn")).count());
                    }
                }
            }
        }
    }
}
