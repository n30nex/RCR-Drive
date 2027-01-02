package org.canadaverse.rcr;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.canadaverse.rcr.Delivery.Status;

/** A bounded set of first valid public positions for one consented drive, not tracks. */
public final class RadioReports {
    private static final int BATCH=100, MAX=4096;
    private static final SecureRandom RANDOM=new SecureRandom();
    private final Map<String,JsonObject> planes=new LinkedHashMap<>(), nodes=new LinkedHashMap<>();
    private final long start;
    private boolean full;

    public RadioReports(long startSeconds) { start=startSeconds; }
    public record Part(String payload,int planes,int nodes) {}
    public int size() {return planes.size()+nodes.size();}
    public boolean full() {return full;}

    private static boolean located(Double lat,Double lon) {
        return lat!=null && lon!=null && Math.abs(lat)<=90 && Math.abs(lon)<=180 &&
               !(lat==0.0 && lon==0.0);
    }
    private boolean fresh(long window,long heard,long now) {
        return start>0 && window>=start && heard>window && heard<=now && now-heard<=60;
    }
    private static String utc(long heard) {
        return DriveCsv.TIME.format(Instant.ofEpochSecond(heard).atZone(ZoneOffset.UTC));
    }
    private boolean first(Map<String,JsonObject> rows,String id) {
        if(rows.containsKey(id))return false;
        if(rows.size()<MAX)return true;
        full=true;
        return false;
    }

    public void aircraft(long window,AircraftReport report,long now) {
        if(report==null || report.type!=3 || !located(report.latitude,report.longitude) ||
           report.address<=0 || report.address>=0xffffff ||
           !fresh(window,report.receivedMillis/1000L,now))return;
        String id=String.format(Locale.ROOT,"%06X",report.address);
        if(!first(planes,id))return;
        var row=new JsonObject();
        row.addProperty("icao",id);
        row.addProperty("lat",report.latitude);
        row.addProperty("lon",report.longitude);
        if(report.altitudeFeet!=null)row.addProperty("alt_ft",report.altitudeFeet);
        row.addProperty("first_seen",utc(report.receivedMillis/1000L));
        row.addProperty("type","ADSB");
        planes.put(id,row);
    }

    public void mesh(long window,String network,String id,String role,double lat,double lon,long heard,long now) {
        if(!fresh(window,heard,now) || !located(lat,lon) || role==null || id==null ||
           !role.matches("[A-Za-z][A-Za-z0-9_ -]{0,31}"))return;
        if("meshcore".equals(network)) {
            if(!id.matches("[0-9a-f]{16}"))return;
        } else if("meshtastic".equals(network)) {
            if(!id.matches("[0-9a-f]{8}"))return;
        } else return;
        String identity=network+":"+id;
        if(id.matches("0+|f+") || !first(nodes,identity))return;
        var row=new JsonObject();
        row.addProperty("node_id",id);
        row.addProperty("node_type",role);
        row.addProperty("name",id);
        row.addProperty("lat",lat);
        row.addProperty("lon",lon);
        row.add("rssi",JsonNull.INSTANCE);
        row.addProperty("first_seen",utc(heard));
        row.addProperty("type","MESHCORE");
        row.addProperty("network",network);
        nodes.put(identity,row);
    }

    /** Separate batches let each receiver have its own acknowledgement. */
    public List<Part> finish() {
        var out=new ArrayList<Part>();
        split(out,planes.values(),true);
        split(out,nodes.values(),false);
        planes.clear();
        nodes.clear();
        return out;
    }
    private static void split(List<Part> out,Collection<JsonObject> observations,boolean air) {
        var it=observations.iterator();
        while(it.hasNext()) {
            var rows=new JsonArray();
            while(rows.size()<BATCH && it.hasNext())rows.add(it.next());
            var root=new JsonObject();
            root.add("networks",new JsonArray());
            root.add("aircraft",air?rows:new JsonArray());
            root.add("meshcore_nodes",air?new JsonArray():rows);
            out.add(new Part(root.toString(),air?rows.size():0,air?0:rows.size()));
        }
    }
    private static String hex(byte[] bytes) {
        var out=new StringBuilder(2*bytes.length);
        for(byte b:bytes)out.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        return out.toString();
    }
    public static byte[] sign(String key,Part part) throws GeneralSecurityException {
        var nonce=new byte[8];
        RANDOM.nextBytes(nonce);
        return sign(key,part,hex(nonce));
    }
    static byte[] sign(String key,Part part,String nonce) throws GeneralSecurityException {
        if(!key.matches("[a-fA-F0-9]{64}") || !nonce.matches("[a-f0-9]{16}") ||
           part.payload.length()>65536 || part.planes+part.nodes<1 || part.planes+part.nodes>BATCH)
            throw new IllegalArgumentException("Invalid radio submission");
        String data=Base64.getEncoder().encodeToString(part.payload.getBytes(StandardCharsets.UTF_8));
        var mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.US_ASCII),"HmacSHA256"));
        var envelope=new JsonObject();
        envelope.addProperty("data",data);
        envelope.addProperty("nonce",nonce);
        envelope.addProperty("sig",hex(mac.doFinal((nonce+data).getBytes(StandardCharsets.US_ASCII))));
        return envelope.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** HTTP success by itself does not prove WDG recorded any radio reports. */
    public static Delivery.Receipt receipt(Part part,int code,String text) {
        var base=Delivery.receipt(false,code,text,0);
        if(base.state()!=Status.RECEIVED)return new Delivery.Receipt(base.state());
        var obj=JsonParser.parseString(text).getAsJsonObject();
        String kind=part.planes>0?"aircraft":"meshcore";
        int count=part.planes+part.nodes;
        int accepted=Delivery.count(obj,kind+"_imported");
        int known=Delivery.count(obj,kind+"_already_seen");
        if(accepted<0 || accepted>count || (obj.has(kind+"_already_seen") && known<0) ||
           (long)accepted+Math.max(0,known)!=count) return new Delivery.Receipt(Status.UNKNOWN);
        return new Delivery.Receipt(Status.RECEIVED,accepted,-1);
    }
}
