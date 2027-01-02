package org.canadaverse.rcr;

import org.apache.commons.csv.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Pattern;

/** Streaming WiGLE 1.6 import. Only totals survive analysis; contents are never logged. */
public final class DriveCsv {
    public static final int MAX_BYTES=40_000_000;
    public static final String HEAD="WigleWifi-1.6,appRelease=RCR-Drive,model=Android\r\n"+
        "MAC,SSID,AuthMode,FirstSeen,Channel,Frequency,RSSI,CurrentLatitude,CurrentLongitude,AltitudeMeters,AccuracyMeters,RCOIs,MfgrId,Type\r\n";
    public static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss",Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern ID=Pattern.compile("[0-9a-fA-F]{12}");
    public record Report(int rows,int wifi,int fixed,int ble,int skipped,int eligible,List<Density.Sample> areas) {}
    private static final class Bin {
        int wifi,ble;
        final Set<Long> windows=new HashSet<>();
    }
    private static double value(String field,double fallback) {
        double n=field.isEmpty()?fallback:Double.parseDouble(field);
        if(!Double.isFinite(n)) throw new IllegalArgumentException();
        return n;
    }
    public static boolean optOut(String name) {
        String lower=name.trim().toLowerCase(Locale.ROOT);
        return lower.endsWith("_nomap") || lower.endsWith("_optout");
    }
    public static boolean validAddress(String address) {
        String flat=address.trim().replace(":","").replace("-","");
        return ID.matcher(flat).matches() && !"000000000000".equals(flat)
            && !"ffffffffffff".equalsIgnoreCase(flat) && !"020000000000".equals(flat);
    }
    private interface Source { InputStream open() throws IOException; }
    private interface Visit { void row(String[] data) throws IOException; }
    public static Report analyze(InputStream input,OutputStream approvedCsv) throws IOException {
        var buffer=new ByteArrayOutputStream();
        byte[] part=new byte[32768];
        for(int n;(n=input.read(part))!=-1;){
            if(n+buffer.size()>MAX_BYTES) throw new IOException("File too large");
            buffer.write(part,0,n);
        }
        byte[] bytes=buffer.toByteArray();
        return run(Collections.singletonList(()->new ByteArrayInputStream(bytes)),approvedCsv);
    }
    // Android passes immutable, app-private files. Reopen them instead of holding a trip in memory.
    public static Report batch(Collection<File> files, OutputStream approvedCsv) throws IOException {
        if(files.isEmpty() || files.size()>32) throw new IOException("Invalid file count");
        List<Source> sources=new ArrayList<>();
        long total=0;
        for(File file:new LinkedHashSet<>(files)) {
            if(!file.isFile() || (total+=file.length())>MAX_BYTES) throw new IOException("Invalid file size");
            sources.add(()->new BufferedInputStream(new FileInputStream(file)));
        }
        return run(sources,approvedCsv);
    }
    private static int visit(List<Source> sources,boolean privacyPass,Visit visitor) throws IOException {
        int rows=0;
        for(Source source:sources)try(var input=source.open();
            var reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
            var csv=CSVFormat.RFC4180.parse(reader)) {
            var iter=csv.iterator();
            if(!iter.hasNext()) throw new IOException("Empty file");
            CSVRecord first=iter.next();
            if(first.get(0).replace("\ufeff","").startsWith("WigleWifi-")) {
                if(!iter.hasNext()) throw new IOException("No CSV header");
                first=iter.next();
            }
            Map<String,Integer> cols=new HashMap<>();
            for(int i=0;i<first.size();i++){
                String key=first.get(i).replace("\ufeff","").trim().toLowerCase(Locale.ROOT);
                if(cols.put(key,i)!=null) throw new IOException("Duplicate header");
            }
            String[] fields={"mac","ssid","authmode","firstseen","channel","frequency","rssi","currentlatitude",
                "currentlongitude","altitudemeters","accuracymeters","rcois","mfgrid","type"};
            int[] at=new int[fields.length];
            for(int i=0;i<fields.length;i++) {
                at[i]=cols.getOrDefault(fields[i],-1);
                if(at[i]<0 && i!=2 && i!=5 && i!=9 && i!=10 && i!=11 && i!=12)
                    throw new IOException("Not a supported WiGLE file");
            }
            while(iter.hasNext()) {
                CSVRecord row=iter.next();
                if(++rows>300_000)throw new IOException("Too many samples");
                if(privacyPass) {
                    if(row.isSet(at[0]) && row.isSet(at[1])) visitor.row(new String[]{row.get(at[0]),row.get(at[1])});
                    continue;
                }
                if(row.size()!=first.size()) continue;
                String[] r=new String[at.length];
                for(int i=0;i<at.length;i++) r[i]=at[i]<0?"":row.get(at[i]);
                visitor.row(r);
            }
        } catch(UncheckedIOException|IllegalStateException e) {throw new IOException("Malformed CSV",e);}
        return rows;
    }
    private static long address(String value) {
        return Long.parseLong(value.trim().replace(":","").replace("-",""),16);
    }
    private static final class Tally {
        int eligible,fixed;
    }
    private static Report run(List<Source> sources, OutputStream approvedCsv) throws IOException {
        Map<Integer,Bin> bins=new HashMap<>();
        Set<Long> wifi=new HashSet<>(),ble=new HashSet<>(),optedOut=new HashSet<>();
        var counts=new Tally();
        // A later advertisement or a different receiver file can reveal a hidden opt-out.
        int rows=visit(sources,true,r->{
            if(optOut(r[1]) && validAddress(r[0])) optedOut.add(address(r[0]));
        });
        if(approvedCsv!=null) approvedCsv.write(HEAD.getBytes(StandardCharsets.UTF_8));
        try(var out=approvedCsv==null?null:CSVFormat.RFC4180.print(new OutputStreamWriter(approvedCsv,StandardCharsets.UTF_8))) {
            visit(sources,false,r->{
                String type=r[13].trim().toUpperCase(Locale.ROOT);
                if("BTLE".equals(type)) type="BLE";
                boolean isWifi="WIFI".equals(type);
                if(!isWifi && !"BLE".equals(type) && !"BT".equals(type))return;
                r[0]=r[0].trim();
                if(!validAddress(r[0]))return;
                long ident=address(r[0]);
                if(optedOut.contains(ident) || r[1].length()>128 || r[2].length()>512) return;
                try {
                    long second=LocalDateTime.parse(r[3],TIME).toEpochSecond(ZoneOffset.UTC);
                    double lat=value(r[7],0),lon=value(r[8],0),accuracy=value(r[10],0);
                    int signal=Integer.parseInt(r[6]);
                    if(Math.abs(lat)>90||Math.abs(lon)>180||(lat==0&&lon==0)||accuracy<0||accuracy>50||
                        signal < -127 || signal>0 || r[3].compareTo("2000")<0)return;
                    double ch=value(r[4],0), freq=value(r[5],0), alt=value(r[9],0);
                    if(ch<0 || ch>10000 || freq<0 || freq>100000 || Math.abs(alt)>20000)return;
                    for(int i:new int[]{4,5,6,7,8,9,10})if(r[i].length()>30 || r[i].startsWith("+"))return;
                    int area=Density.id(lat,lon);
                    boolean fresh=(isWifi?wifi:ble).add(ident);
                    // The U/L and group bits exclude private and multicast addresses.
                    // Only WDGWars can establish actual eligibility and ownership.
                    boolean candidate=isWifi && ((ident >>> 40)&3)==0;
                    if(candidate && fresh) counts.fixed++;
                    if(Density.valid(area) && lat>=42.79 && lat<43.82 && lon>=-81 && lon< -79.55) {
                        Bin bin=bins.computeIfAbsent(area,ignored->new Bin());
                        bin.windows.add(second/5);
                        if(fresh) { if(candidate)bin.wifi++;else if(!isWifi)bin.ble++; }
                    }
                    if(out!=null) {
                        // No collector metadata, names or optional identifier columns in the submit copy.
                        out.printRecord(r[0],"","",r[3],r[4],r[5],r[6],r[7],r[8],r[9],r[10],"","",type);
                    }
                    counts.eligible++;
                } catch(IllegalArgumentException|java.time.DateTimeException ignored) {
                    // Reject malformed or stale-format samples instead of inventing values.
                }
            });
        }
        if(counts.eligible==0) throw new EmptyDrive();
        List<Density.Sample> areas=new ArrayList<>();
        for(var row:bins.entrySet()) {
            Bin b=row.getValue();
            var a=new Density.Sample(row.getKey(),b.wifi,b.ble,Math.min(8640,b.windows.size()));
            if(a.useful()) areas.add(a);
        }
        areas.sort(Comparator.comparingInt(Density.Sample::id));
        return new Report(rows,wifi.size(),counts.fixed,ble.size(),rows-counts.eligible,counts.eligible,Collections.unmodifiableList(areas));
    }
    public static final class EmptyDrive extends IOException {
        EmptyDrive(){super("No eligible observations");}
    }
}
