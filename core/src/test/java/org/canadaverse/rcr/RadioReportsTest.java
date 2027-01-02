package org.canadaverse.rcr;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.canadaverse.rcr.Delivery.Status.*;

public class RadioReportsTest {
    private static final long START=1750000000L;
    private static AircraftReport plane(int id,int type,long at,Double latitude,Double longitude) {
        return new AircraftReport(at*1000,id,type,"IGNORE",31000,280,330,-200,latitude,longitude);
    }
    private static final String NODE="1234567890abcdef";
    private static final RadioReports.Part PART=new RadioReports.Part(
        "{\"networks\":[],\"aircraft\":[{}],\"meshcore_nodes\":[]}",1,0);

    @Test public void rejectsOldFramesAndMalformedPositions() {
        var group=new RadioReports(START);
        for(long heard:new long[]{START-1,START,START+2,START+100})
            group.aircraft(START+2,plane(1,3,heard,43.0,-80.0),START+10);
        group.aircraft(START-1,plane(1,3,START+2,43.0,-80.0),START+10);
        group.aircraft(START,plane(1,3,START+2,43.0,-80.0),START+63);
        for(var p:List.of(plane(0,3,START+4,43.0,-80.0),plane(0xffffff,3,START+4,43.0,-80.0),
                plane(1,3,START+4,null,-80.0),plane(1,3,START+4,0.0,0.0),plane(1,3,START+4,Double.NaN,-80.0),
                plane(1,3,START+4,-91.0,0.0),plane(1,3,START+4,40.0,-181.0),plane(1,2,START+4,43.0,-80.0)))
            group.aircraft(START,p,START+5);
        for(String s:List.of("name","12345678","0000000000000000","ffffffffffffffff","zzzzzzzzzzzzzzzz"))
            group.mesh(START,"meshcore",s,"repeater",43,-80,START+1,START+2);
        group.mesh(START,"other",NODE,"repeater",43,-80,START+1,START+2);
        group.mesh(START,"meshtastic",NODE,"repeater",43,-80,START+1,START+2);
        group.mesh(START,"meshcore",NODE,"repeater",43,-80,START,START+2);
        group.mesh(START,"meshcore",NODE,"repeater",0,0,START+1,START+2);
        assertTrue(group.finish().isEmpty());
    }
    @Test public void positionsAreFirstOnlyAndNoPrivateFields() {
        var group=new RadioReports(START);
        for(int i=1;i<=3;i++) {
            group.aircraft(START,plane(10,3,START+i,42.0+i,-80.0),START+10);
            group.mesh(START,"meshcore",NODE,"repeater",42+i,-80,START+i,START+10);
            group.mesh(START,"meshtastic","12345678","CLIENT",42+i,-80,START+i,START+10);
        }
        assertEquals(3,group.size());
        var parts=group.finish();
        assertEquals(2,parts.size());
        assertEquals(0,group.size());
        assertTrue(group.finish().isEmpty());
        assertFalse(parts.get(0).payload().contains("IGNORE"));
        var a=JsonParser.parseString(parts.get(0).payload()).getAsJsonObject();
        var m=JsonParser.parseString(parts.get(1).payload()).getAsJsonObject();
        assertEquals(0,a.getAsJsonArray("meshcore_nodes").size());
        assertEquals(0,m.getAsJsonArray("aircraft").size());
        assertEquals(0,a.getAsJsonArray("networks").size());
        var row=a.getAsJsonArray("aircraft").get(0).getAsJsonObject();
        assertEquals("00000A",row.get("icao").getAsString());
        assertEquals(43,row.get("lat").getAsInt());
        assertEquals(2,m.getAsJsonArray("meshcore_nodes").size());
        assertEquals(NODE,m.getAsJsonArray("meshcore_nodes").get(0).getAsJsonObject().get("name").getAsString());
    }
    @Test public void boundedAndSeparated() {
        var group=new RadioReports(START);
        for(int i=1;i<5000;i++)group.aircraft(START,plane(i,3,START+1,43.0,-80.0),START+2);
        assertTrue(group.full());
        var parts=group.finish();
        assertEquals(41,parts.size());
        assertEquals(96,parts.get(40).planes());
        for(var p:parts)assertTrue(p.planes()<=100 && p.nodes()==0);
    }
    @Test public void independentFixture() throws Exception {
        var encoded=RadioReports.sign("0".repeat(64),PART,"abcdef0112345678");
        var envelope=JsonParser.parseString(new String(encoded,StandardCharsets.US_ASCII)).getAsJsonObject();
        assertEquals("18fa0e3a8f9b93ba0dbb2af761717a70e7380fa1bc9b49d9c81bdbc9bc650f9b",envelope.get("sig").getAsString());
        assertEquals("eyJuZXR3b3JrcyI6W10sImFpcmNyYWZ0Ijpbe31dLCJtZXNoY29yZV9ub2RlcyI6W119",envelope.get("data").getAsString());
        assertThrows(IllegalArgumentException.class,()->RadioReports.sign("invalid",PART));
        assertThrows(IllegalArgumentException.class,()->RadioReports.sign("0".repeat(64),PART,""));
    }
    @Test public void confirmActualCountsOnly() {
        for(String json:List.of("{}", "{\"ok\":true}", "{\"ok\":true,\"aircraft_imported\":0}",
               "{\"ok\":true,\"aircraft_imported\":2}", "{\"ok\":true,\"aircraft_imported\":1,\"aircraft_already_seen\":1}",
               "{\"ok\":true,\"aircraft_imported\":1,\"aircraft_already_seen\":-1}",
               "{\"ok\":true,\"aircraft_imported\":1,\"aircraft_imported\":1}"))
            assertEquals(UNKNOWN,RadioReports.receipt(PART,200,json).state());
        assertEquals(RECEIVED,RadioReports.receipt(PART,200,"{\"ok\":true,\"aircraft_imported\":1}").state());
        assertEquals(RECEIVED,RadioReports.receipt(PART,200,
            "{\"ok\":true,\"aircraft_imported\":0,\"aircraft_already_seen\":1}").state());
        var two=new RadioReports.Part("",0,2);
        var r=RadioReports.receipt(two,200,"{\"ok\":true,\"meshcore_imported\":1,\"meshcore_already_seen\":1}");
        assertEquals(RECEIVED,r.state());
        assertEquals(1,r.imported());
        assertEquals(AUTH,RadioReports.receipt(PART,401,"").state());
        assertEquals(QUEUED,RadioReports.receipt(PART,429,"").state());
        assertEquals(UNKNOWN,RadioReports.receipt(PART,500,"").state());
        assertEquals(PENDING,RadioReports.receipt(PART,202,"").state());
    }
}
