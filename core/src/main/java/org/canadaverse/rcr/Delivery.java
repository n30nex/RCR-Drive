package org.canadaverse.rcr;

import com.google.gson.*;
import com.google.gson.stream.*;
import java.io.*;
import java.util.*;

/** The team and the game deliberately have different data contracts. */
public final class Delivery {
    private Delivery() {}
    public enum Status { REVIEW, QUEUED, SENDING, RECEIVED, PENDING, UNKNOWN, REFUSED, EMPTY, AUTH, DUPLICATE }
    public record Receipt(Status state, int imported, int captured) {
        public Receipt(Status s) { this(s,-1,-1); }
    }
    public static JsonArray rows(Collection<Density.Sample> observations,boolean shared) {
        var rows=new JsonArray();
        for(var a:observations) if(!shared || a.shareable()) {
            var row=new JsonArray();
            row.add(a.id());row.add(a.wifi());row.add(a.ble());row.add(a.windows());
            rows.add(row);
        }
        return rows;
    }
    public static String contribution(String nonce,Collection<Density.Sample> samples) {
        if(!nonce.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("Invalid receipt");
        var root=new JsonObject();
        root.addProperty("v",1);
        root.addProperty("nonce",nonce);
        var data=rows(samples,true);
        if(data.size()==0 || data.size()>4096) throw new IllegalArgumentException("Area count outside limits");
        root.add("areas",data);
        return root.toString();
    }
    public static List<Density.Sample> fromStorage(String rows) {
        var samples=new ArrayList<Density.Sample>();
        for(var el:JsonParser.parseString(rows).getAsJsonArray()) {
            var a=el.getAsJsonArray();
            samples.add(new Density.Sample(a.get(0).getAsInt(),a.get(1).getAsInt(),a.get(2).getAsInt(),a.get(3).getAsInt()));
        }
        return samples;
    }
    public static Map<Integer,Double> readTeam(String body) {
        var root=JsonParser.parseString(body).getAsJsonObject();
        if(!yes(root,"ok") || !yes(root,"write") || count(root,"v")!=1)
            throw new IllegalArgumentException("Invalid team response");
        Map<Integer,Double> out=new HashMap<>();
        for(var el:root.getAsJsonArray("areas")) {
            var row=el.getAsJsonArray();
            int id=integer(row.get(0)), score=integer(row.get(1));
            if(row.size()!=2 || !Density.valid(id)||score<0||score>100||out.put(id,score/100.)!=null)
                throw new IllegalArgumentException("Invalid area data");
        }
        return out;
    }
    private static int integer(JsonElement e) {
        if(e==null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber())return -1;
        try {return e.getAsBigDecimal().intValueExact();} catch(RuntimeException ignored) {return -1;}
    }
    static int count(JsonObject data,String name) {return integer(data.get(name));}
    private static boolean yes(JsonObject data,String name) {
        var value=data.get(name);
        return value!=null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() && value.getAsBoolean();
    }
    public static boolean validPlayer(String body) {
        try {
            var root=JsonParser.parseString(body).getAsJsonObject();
            return yes(root,"ok") && root.getAsJsonPrimitive("username").isString() &&
                !root.get("username").getAsString().trim().isEmpty();
        }catch(RuntimeException ignored) {return false;}
    }
    private static boolean conflict(JsonObject data) {
        for(var pair:data.entrySet()) {
            String key=pair.getKey().toLowerCase(Locale.ROOT);
            var value=pair.getValue();
            if(value.isJsonNull())continue;
            switch(key) {
                case "ok": case "success":
                    if(!yes(data,pair.getKey())) return true;
                    break;
                case "failed": case "partial": case "error": case "errors": case "rejected":
                    if(!(value.isJsonPrimitive() && (integer(value)==0 ||
                        (value.getAsJsonPrimitive().isBoolean() && !value.getAsBoolean()))) &&
                        !(value.isJsonArray() && value.getAsJsonArray().size()==0))return true;
                    break;
                case "status":
                    if(!value.isJsonPrimitive()||!value.getAsString().matches("(?i)ok|success|completed|done|accepted|queued|pending|processing"))return true;
                    break;
                case "result": case "response":
                    if(!value.isJsonObject() || conflict(value.getAsJsonObject()) ||
                        value.getAsJsonObject().has("job_id"))return true;
                    break;
                default: break;
            }
        }
        return false;
    }
    // Disallow duplicate field names before constructing an acknowledgment object.
    private static void unique(JsonReader in,int depth) throws IOException {
        if(depth>12)throw new IOException("Response too deep");
        if(in.peek()==JsonToken.BEGIN_OBJECT) {
            in.beginObject();Set<String> fields=new HashSet<>();
            while(in.hasNext()){
                if(!fields.add(in.nextName().toLowerCase(Locale.ROOT))) throw new IOException("Duplicate fields");
                unique(in,depth+1);
            }
            in.endObject();
        } else if(in.peek()==JsonToken.BEGIN_ARRAY) {
            in.beginArray();
            while(in.hasNext())unique(in,depth+1);
            in.endArray();
        } else in.skipValue();
    }
    public static Receipt receipt(boolean team,int code,String text,int expected) {
        if(code==401 || code==403) return new Receipt(Status.AUTH);
        if(code==429) return new Receipt(Status.QUEUED);
        if(code>=400 && code<500 && code!=409 && code!=408) return new Receipt(Status.REFUSED);
        if(code>=500 || code==408)return new Receipt(team?Status.QUEUED:Status.UNKNOWN);
        if(!team && code==202)return new Receipt(Status.PENDING);
        try {
            if(text.length()>65536)return new Receipt(Status.UNKNOWN);
            try(var in=new JsonReader(new StringReader(text))) {
                in.setStrictness(Strictness.STRICT);
                unique(in,0);
                if(in.peek()!=JsonToken.END_DOCUMENT)return new Receipt(Status.UNKNOWN);
            }
            JsonObject body=JsonParser.parseString(text).getAsJsonObject();
            if(!team && code==409 && yes(body,"duplicate_upload")) return new Receipt(Status.DUPLICATE);
            if(code!=200 && code!=201 || conflict(body))return new Receipt(Status.UNKNOWN);
            if(team) {
                return new Receipt(yes(body,"ok") && expected>0 && count(body,"areas")==expected?
                    Status.RECEIVED:Status.UNKNOWN);
            }
            if((body.has("job_id") && !body.get("job_id").isJsonNull()) || yes(body,"queued") ||
                (body.has("status") && body.get("status").getAsString().matches("(?i)queued|pending|processing")))
                return new Receipt(Status.PENDING);
            if(!yes(body,"ok") && !yes(body,"success"))return new Receipt(Status.UNKNOWN);
            return new Receipt(Status.RECEIVED,count(body,"imported"),count(body,"captured"));
        } catch(IOException|RuntimeException ignored) {return new Receipt(Status.UNKNOWN);}
    }
}
