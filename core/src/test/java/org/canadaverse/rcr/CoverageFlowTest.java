package org.canadaverse.rcr;

import java.nio.charset.StandardCharsets;
import java.io.*;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.canadaverse.rcr.Delivery.*;
import static org.canadaverse.rcr.Delivery.Status.*;

public class CoverageFlowTest {
    private static final int ID=867216028;
    private static final String NONCE="b".repeat(32);
    @Test public void sameCellAtBothEdges() {
        for(int a:new int[]{8558,8600,8672,8763})for(int b:new int[]{15911,16025,16028,16200}) {
            int id=a*100000+b;
            for(double fraction:new double[]{.0,.00007,.0049999}){
                var p=new Geo.P(Density.y(id)+fraction,Density.x(id)+fraction);
                assertEquals(id,Density.id(p));
                assertEquals(p.key(),Density.square(id));
                assertTrue(Density.valid(id));
            }
        }
    }
    @Test public void noBleTerritory() {
        var s=new Density.Sample(ID,16,0,10);
        var busy=new Density.Sample(ID,16,100000,10);
        assertEquals(s.rate(),busy.rate(),0);
        assertEquals(0,Density.EMPTY.withHistory(List.of(new Density.Sample(ID,0,55,8)),Map.of()).strength(ID),0);
        assertTrue(new Density.Sample(ID,140,8,10).rate()>.6);
        assertTrue(new Density.Sample(ID,140,8,100).rate()<.2);
    }
    @Test public void rankingAndSharing() {
        var samples=List.of(new Density.Sample(ID,114,32,10), new Density.Sample(ID+1,20,0,2));
        assertEquals("{\"v\":1,\"nonce\":\""+NONCE+"\",\"areas\":[[867216028,114,32,10]]}",contribution(NONCE,samples));
        assertEquals(samples,fromStorage(rows(samples,false).toString()));
        assertThrows(IllegalArgumentException.class,()->contribution(NONCE,List.of(samples.get(1))));
        var team=readTeam("{\"ok\":true,\"write\":true,\"v\":1,\"areas\":[[867216028,65]]}");
        var combined=Density.EMPTY.withHistory(samples,team);
        assertTrue(combined.strength(ID)>.45);
        assertEquals(Density.Source.BOTH,combined.zones(Density.square(ID)).get(0).source());
        assertThrows(IllegalArgumentException.class,()->readTeam("{\"ok\":true,\"write\":true,\"v\":1,\"areas\":[[0,456]]}"));
    }
    @Test public void extraHeatDedupesAndClips() {
        var p=new Geo.P(Density.y(ID)+.0005,Density.x(ID)+.0005);
        var q=new Geo.P(p.lat()+.002,p.lon());
        var a=new Coverage(List.of(p.key()));var b=new Coverage(List.of(p.key()));
        b.add(List.of(p,q,p));
        var model=Density.EMPTY.withHistory(List.of(),Map.of(ID,1.));
        assertTrue(a.extraHeat(b,p.key(),model)>300);
        assertEquals(222,b.inZone(p.key(),ID),9);
        a.merge(b);
        assertEquals(0,a.extraHeat(b,p.key(),model),.01);
        assertEquals(0,b.inZone(p.key()+1,ID),0);
    }
    @Test public void parseBiscuitAndDurin() throws Exception {
        String fixture="\ufeff"+DriveCsv.HEAD;
        for(int i=0;i<31;i++){
            String id=String.format(Locale.ROOT,"%02x:00:11:22:33:%02x",i==27?2:0,i==29?0:i);
            fixture+=id+","+(i==26?"private_nomap":"\"line,\nlabel\"")+",,2026-12-28 15:00:"+
                String.format(Locale.ROOT,"%02d",i)+",6,2437,-44,43.361,-80.139,,5,,,"+
                (i==30?"LTE":i==28?"BLE":"WIFI")+"\r\n";
        }
        var bytes=new ByteArrayOutputStream();
        var report=DriveCsv.analyze(new ByteArrayInputStream(fixture.getBytes(StandardCharsets.UTF_8)),bytes);
        assertEquals(31,report.rows());assertEquals(27,report.wifi());
        assertEquals(26,report.fixed());assertEquals(1,report.ble());
        assertEquals(2,report.skipped());
        assertEquals(1,report.areas().size());
        assertEquals(26,report.areas().get(0).wifi());
        assertEquals(6,report.areas().get(0).windows());
        assertFalse(bytes.toString(StandardCharsets.UTF_8).contains("label"));
        assertFalse(bytes.toString(StandardCharsets.UTF_8).contains("nomap"));
        assertEquals(26,DriveCsv.analyze(new ByteArrayInputStream(bytes.toByteArray()),null).fixed());
        assertThrows(IOException.class,()->DriveCsv.analyze(new ByteArrayInputStream("anything".getBytes()),null));
    }
    @Test public void optOutAcrossReceiversAndOrders() throws Exception {
        String visible="00:0A:11:22:33:A0";
        String suffix=",,2026-12-28 15:00:00,6,2437,-44,43.361,-80.139,,5,,,WIFI\r\n";
        String ap=DriveCsv.HEAD+visible+","+suffix+"00:0A:11:22:33:B0,\"shop, plaza\""+suffix;
        for(String opt:List.of("owner_nomap","OWNER_OptOut ")) {
            String cl=DriveCsv.HEAD+"00-0a-11-22-33-a0,"+opt+suffix;
            File a=File.createTempFile("synthetic-ap-", ".csv"), b=File.createTempFile("synthetic-cl-", ".csv");
            try {
                java.nio.file.Files.writeString(a.toPath(),ap);
                java.nio.file.Files.writeString(b.toPath(),cl);
                for(var files:List.of(List.of(a,b,a),List.of(b,a))) {
                    var bytes=new ByteArrayOutputStream();
                    var report=DriveCsv.batch(files,bytes);
                    assertEquals(3,report.rows());assertEquals(1,report.wifi());
                    assertEquals(1,report.fixed());assertEquals(1,report.eligible());
                    assertFalse(bytes.toString(StandardCharsets.UTF_8).contains(visible));
                    assertFalse(bytes.toString(StandardCharsets.UTF_8).contains("plaza"));
                }
                for(String broken:List.of(" "+visible+","+opt,visible+","+opt+suffix.trim()+",",
                    " "+visible+" ,"+opt+suffix)) {
                    java.nio.file.Files.writeString(b.toPath(),DriveCsv.HEAD+broken);
                    var clean=new ByteArrayOutputStream();
                    var result=DriveCsv.batch(List.of(a,b),clean);
                    assertEquals(1,result.wifi());
                    assertFalse(clean.toString(StandardCharsets.UTF_8).contains(visible));
                }
                var oneFile=ap+cl.substring(DriveCsv.HEAD.length());
                var bytes=new ByteArrayOutputStream();
                assertEquals(1,DriveCsv.analyze(new ByteArrayInputStream(oneFile.getBytes(StandardCharsets.UTF_8)),bytes).fixed());
                assertFalse(bytes.toString(StandardCharsets.UTF_8).contains(visible));
            } finally {a.delete();b.delete();}
        }
    }
    @Test public void receiptsAreNotScores() {
        for(String msg:List.of("","{\"ok\":\"true\"}","{\"ok\":true,\"ok\":false}","{\"ok\":true,\"result\":{\"rejected\":2}}",
            "{\"ok\":true,\"error\":\"not accepted\"}","{\"ok\":true,\"partial\":true}","{\"ok\":true}junk",
            "{\"ok\":true,\"success\":false}","{\"ok\":true,\"rejected\":0.001}"))
            assertEquals(UNKNOWN,receipt(false,200,msg,0).state());
        assertEquals(new Receipt(RECEIVED,3,2),receipt(false,200,"{\"ok\":true,\"imported\":3,\"captured\":2}",0));
        assertEquals(-1,receipt(false,200,"{\"success\":true}",0).captured());
        assertEquals(PENDING,receipt(false,202,"",0).state());
        assertEquals(PENDING,receipt(false,200,"{\"ok\":true,\"job_id\":\"job\"}",0).state());
        assertEquals(AUTH,receipt(false,401,"",0).state());
        assertEquals(UNKNOWN,receipt(false,503,"",0).state());
        assertEquals(QUEUED,receipt(true,503,"",0).state());
        assertEquals(UNKNOWN,receipt(true,200,"{\"ok\":true,\"areas\":1}",2).state());
        assertEquals(RECEIVED,receipt(true,200,"{\"ok\":true,\"areas\":2}",2).state());
    }
}
