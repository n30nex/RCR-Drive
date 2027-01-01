package org.canadaverse.rcr;

import com.google.gson.*;
import java.util.*;

/** Public team snapshots only. No account, collector records, or trip coordinates. */
public final class Game {
    public static final String RCR = "Royal City Recon";
    public enum Focus { NEARBY, TAKE, HOLD }
    public record Club(String name, String color) {}
    public record History(int changes, long lastChange, String previous) {}
    public record Board(long checked, long through, int rank, int members, long detections,
                        Map<Integer,Club> owners, Set<Integer> gains, Set<Integer> losses, boolean dayValid,
                        Map<Integer,History> history, long historyStart) {
        public boolean ours(int id) { return owners.containsKey(id) && RCR.equals(owners.get(id).name); }
        public List<Integer> nearby(Geo.P origin,Collection<Integer> roads,Collection<Integer> selected,Focus focus) {
            // Compare squares in the same local travel band first. Within that band,
            // surface recent losses (Take) and recent gains (Hold) before stable cells.
            var distance=new HashMap<Integer,Double>();
            for(int id:roads) {
                if(selected.contains(id)) continue;
                if(focus==Focus.HOLD && !ours(id)) continue;
                if(focus==Focus.TAKE && (!owners.containsKey(id)||ours(id))) continue;
                double metres=origin.distance(Geo.center(id));
                if(metres<=30000) distance.put(id,metres);
            }
            var sorted=new ArrayList<>(distance.keySet());
            Comparator<Integer> closest=Comparator.comparingDouble(distance::get);
            if(focus!=Focus.NEARBY) {
                var byBand=Comparator.comparingInt((Integer id)->(int)(distance.get(id)/5000));
                closest=byBand.thenComparingInt(id->{
                    if(dayValid && (losses.contains(id)||gains.contains(id))) return 0;
                    return history.containsKey(id)?1:2;
                }).thenComparing(closest);
            }
            sorted.sort(closest.thenComparingInt(Integer::intValue));
            return sorted.subList(0,Math.min(24,sorted.size()));
        }
        public double weight(int id) {
            // A transparent allocation preference for optional detours, never an estimate of points.
            if (dayValid && losses.contains(id)) return 1.5;
            History recent = history.get(id);
            if (recent != null && recent.changes > 0) return 1.3;
            if (!owners.containsKey(id)) return 1;
            return ours(id) ? 1.05 : 1.15;
        }
    }
    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("Invalid team data");
    }
    private static int index(JsonArray row) {
        require(row.size()==2);
        double lat=row.get(0).getAsDouble()*50,lon=row.get(1).getAsDouble()*50;
        require(lat>=2080 && lat<=2855 && lon>=-4765 && lon<=-3710 &&
            Math.abs(lat-Math.rint(lat))<1e-6 && Math.abs(lon-Math.rint(lon))<1e-6);
        return Geo.keyFromIndices((int)Math.rint(lat),(int)Math.rint(lon));
    }
    private static void fill(Map<Integer,Club> out, JsonObject group, Club club) {
        require(!club.name.trim().isEmpty() && club.name.length()<=64 && club.color.matches("#[A-Fa-f0-9]{6}"));
        for (JsonElement row:group.getAsJsonArray("cells")) {
            int idx=index(row.getAsJsonArray());
            Club old=out.put(idx,club);
            require(old==null || old.name.equals(club.name));
        }
    }
    private static void region(Map<Integer,Club> teams,JsonObject root) {
        for(JsonElement e:root.getAsJsonArray("others")) {
            JsonObject group=e.getAsJsonObject();
            fill(teams,group,new Club(group.get("name").getAsString(),group.get("color").getAsString()));
        }
        fill(teams,root,new Club(RCR,"#CAFA25"));
    }
    private static boolean day(JsonObject root,long now,Set<Integer> gains,Set<Integer> losses) {
        if (!root.has("changes") || !root.get("changes").isJsonObject()) return false;
        JsonObject c=root.getAsJsonObject("changes");
        if(c.get("gap").getAsBoolean() || !c.get("since").isJsonPrimitive()
            || Math.abs(now-c.get("since").getAsLong()-86400)>3600) return false;
        for (JsonElement row:c.getAsJsonArray("gained")) gains.add(index(row.getAsJsonArray()));
        for (JsonElement row:c.getAsJsonArray("lost")) losses.add(index(row.getAsJsonArray()));
        return true;
    }
    public static Board read(String now,String history) {
        JsonObject root=JsonParser.parseString(now).getAsJsonObject();
        Map<Integer,Club> owners=new HashMap<>();
        long checked=root.get("checked").getAsLong(),through=root.get("gridThrough").getAsLong();
        require(checked>0 && through>0 && through<=checked+60);
        region(owners,root);
        region(owners,root.getAsJsonObject("north"));
        require(!owners.isEmpty() && owners.size()<100000);
        Set<Integer> gains=new HashSet<>(),losses=new HashSet<>();
        boolean valid=day(root,checked,gains,losses) && day(root.getAsJsonObject("north"),checked,gains,losses);
        if(!valid) { gains.clear(); losses.clear(); }
        Map<Integer,History> events=new HashMap<>();
        long start=0;
        if(history!=null) {
            try { start=decode(history,checked,events); }
            catch (RuntimeException ignored) { events.clear(); }
        }
        return new Board(checked,through,root.get("rank").getAsInt(),root.get("members").getAsInt(),
            root.get("total").getAsLong(),Collections.unmodifiableMap(owners),Collections.unmodifiableSet(gains),
            Collections.unmodifiableSet(losses),valid,Collections.unmodifiableMap(events),start);
    }

    private static long decode(String json,long end,Map<Integer,History> out) {
        JsonObject h=JsonParser.parseString(json).getAsJsonObject();
        require(h.get("version").getAsInt()==1);
        List<String> clubs=new ArrayList<>();
        for(var pair:h.getAsJsonArray("clubs")) {
            String name=pair.getAsJsonArray().get(0).getAsString();
            require(name.length()<=64);
            clubs.add(name);
        }
        require(RCR.equals(clubs.get(0)));
        Map<Integer,Integer> prev=new HashMap<>();
        long last=0,start=0;
        for (JsonElement f:h.getAsJsonArray("frames")) {
            JsonObject frame=f.getAsJsonObject();
            long at=frame.get("at").getAsLong();
            require(at>last);
            boolean reset=frame.get("gap").getAsBoolean() || last==0;
            if(reset) {out.clear(); start=at;}
            if(start<end-604800 && at>=end-604800) start=at;
            for(var row:frame.getAsJsonArray("edits")) {
                JsonArray a=row.getAsJsonArray();
                require(a.size()==2);
                int key=Math.abs(a.get(0).getAsInt()), team=a.get(1).getAsInt();
                require(key/10000>=2080 && key/10000<=2855 && key%10000>=3710 && key%10000<=4765);
                require(team>=-1 && team<clubs.size());
                int before=prev.getOrDefault(key,-1);
                if(team>=0) prev.put(key,team); else prev.remove(key);
                if(reset || at<end-604800 || before==team) continue;
                int n=out.containsKey(key)?out.get(key).changes:0;
                out.put(key,new History(n+1,at,before<0?"Unlisted":clubs.get(before)));
            }
            last=at;
        }
        require(last==end);
        return start;
    }
}
