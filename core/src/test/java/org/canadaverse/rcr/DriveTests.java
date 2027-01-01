package org.canadaverse.rcr;

import static org.junit.Assert.*;
import org.junit.Test;
import static org.canadaverse.rcr.Geo.*;
import java.util.*;

public class DriveTests {
    @Test public void demoRingAndBoundaries() {
        var e=Cambridge.EIGHT;
        assertEquals(8,new HashSet<>(e).size());
        for (int row=-1;row<=1;row++) {
            for (int col=-1;col<=1;col++) {
                int key=new P(43.37+row*.02,-80.33+col*.02).key();
                assertEquals(row!=0||col!=0,e.contains(key));
            }
        }
        assertEquals((int)e.get(0),new P(43.38,-80.32).key());
        assertNotEquals((int)e.get(0),new P(43.40,-80.32).key());
        assertNotEquals((int)e.get(0),new P(43.38,-80.30).key());
        for(int key:e)assertEquals(key,center(key).key());
    }
    @Test public void noBenefitForRetracing() {
        int key=Cambridge.EIGHT.get(0);
        P a=new P(43.383,-80.319),b=new P(43.396,-80.302);
        Coverage c=new Coverage(List.of(key));
        c.add(List.of(a,b));
        assertEquals(a.distance(b),Coverage.sum(c.totals()),16);
        double initial=Coverage.sum(c.totals());
        c.add(List.of(b,b.toward(a,.489),a));
        assertEquals(initial,Coverage.sum(c.totals()),5);
    }
    @Test public void clipRegionalRoadThroughTwoSquares() {
        int k=Cambridge.EIGHT.get(0);
        P a=new P(43.37,-80.31),b=new P(43.41,-80.31);
        Coverage c=new Coverage(List.of(k));
        c.add(List.of(a,b));
        assertEquals(2224,Coverage.sum(c.totals()),10);
        assertEquals(2224,clipped(a,b,k),1);
    }
    @Test public void asymmetricOrderAndNoDropping() {
        int[][] matrix={{0,1,2,0},{1,0,60,2},{1,3,0,1},{1,1,1,0}};
        assertEquals(List.of(0,2,1,3),StopOrder.solve(matrix));
        int[][] big=new int[19][19];
        for(int i=0;i<19;i++)for(int j=0;j<19;j++)big[i][j]=Math.abs(i-j);
        List<Integer> order=StopOrder.solve(big);
        assertEquals(19,new HashSet<>(order).size());assertEquals(0,(int)order.get(0));
        assertEquals(18,(int)order.get(18));
        Arrays.fill(big[2],StopOrder.INF);
        assertThrows(Roads.NoRoute.class,()->StopOrder.solve(big));
    }
    @Test public void noisyFixCannotVisit() {
        P a=new P(43.381,-80.31),b=new P(43.399,-80.31);
        var trip=new Roads.Trip(List.of(a,b),List.of(new Roads.Turn(a.distance(b),4,"End","")),a.distance(b),200);
        var g=new Guidance(trip,List.of(a.key()),List.of());
        assertNull(g.update(new Guidance.Fix(a,1000,100,0,-1)));
        assertTrue(g.update(new Guidance.Fix(a,2000,10,0,-1)).visited().isEmpty());
        assertNull(g.update(new Guidance.Fix(a,2000,10,0,-1)));
        assertTrue(g.update(new Guidance.Fix(a.toward(b,.012),4000,10,4,0)).visited().isEmpty());
        assertEquals(1,g.update(new Guidance.Fix(a.toward(b,.08),7000,10,20,0)).visited().size());
        var off=new P(43.387,-80.307);
        for(int i=0;i<3;i++)assertEquals(i==2,g.update(new Guidance.Fix(off,8000+i*1000,8,20,0)).reroute());
        assertTrue(g.pending().isEmpty());
    }
    @Test public void loopDoesNotArriveWhenLeaving(){
        P a=Cambridge.HESPELER,b=new P(43.43,-80.30);
        var trip=new Roads.Trip(List.of(a,b,a),List.of(new Roads.Turn(1700,4,"Finish","")),a.distance(b)*2,240);
        Guidance g=new Guidance(trip,List.of(),List.of());
        for(int i=0;i<6;i++) {
            var f=g.update(new Guidance.Fix(a,3000+i*1000L,9,0,0));
            assertFalse(f.finished());assertEquals(0,f.along(),1);
        }
    }
    @Test public void missedSquareIsReplannedBeforeDestination() {
        // The road crosses only the north-east corner of one cell. A single
        // fix in that corner does not qualify, even if the driver rejoins.
        int key=Cambridge.EIGHT.get(0);
        P a=new P(43.3989,-80.3210),b=new P(43.3989,-80.3188);
        P c=new P(43.407,-80.3188);
        var trip=new Roads.Trip(List.of(a,b,c),List.of(new Roads.Turn(0,0,"Start","",0),
            new Roads.Turn(a.distance(b),-2,"Left","",20),new Roads.Turn(a.distance(b)+b.distance(c),4,"End","",100)),
            a.distance(b)+b.distance(c),100);
        var g=new Guidance(trip,List.of(key),List.of());
        assertFalse(g.update(new Guidance.Fix(a,1000,5,0,-1)).reroute());
        var first=g.update(new Guidance.Fix(b,5000,5,18,90));
        assertTrue(first.visited().isEmpty());
        assertFalse(first.reroute());
        // 20s GPS dropout; the next two observations are already beyond the crossing.
        var left=b.toward(c,.42);
        var f=g.update(new Guidance.Fix(left,25000,6,17,0));
        f=g.update(new Guidance.Fix(left.toward(c,.025),26000,6,16,0));
        assertTrue(f.remaining()>300); assertTrue(f.reroute());
        assertEquals(List.of(key),g.pending());
        assertTrue(g.uniqueMetres()<120);
    }
    @Test public void nextPassCanCountAndVisitedStaysOnReplan() {
        var key=Cambridge.EIGHT.get(0);
        P a=new P(43.3995,-80.321),b=new P(43.3995,-80.319);
        P c=new P(43.402,-80.319),d=new P(43.402,-80.315),e=new P(43.394,-80.315);
        var route=List.of(a,b,c,d,e);
        double length=a.distance(b)+b.distance(c)+c.distance(d)+d.distance(e);
        var t=new Roads.Trip(route,List.of(new Roads.Turn(length,4,"End","",120)),length,120);
        var g=new Guidance(t,List.of(key),List.of());
        g.update(new Guidance.Fix(a,1000,5,0,-1));
        var after=g.update(new Guidance.Fix(c,15000,5,10,0));
        assertFalse(after.reroute());assertFalse(after.finished());
        var rerouted=new Guidance(t,List.of(key,123),List.of(123));
        assertTrue(rerouted.visited().contains(123));
        assertEquals(List.of(key),rerouted.pending());
        assertTrue(rerouted.rehearsal(length).finished());
    }
    @Test public void directionTimingAndProgressAreMonotone() {
        P a=new P(43.38,-80.31),b=new P(43.39,-80.31);
        double distance=a.distance(b);
        var trip=new Roads.Trip(List.of(a,b),List.of(new Roads.Turn(0,0,"Start","",0),
            new Roads.Turn(distance,4,"End","",120)),distance,120);
        var g=new Guidance(trip,List.of(a.key()),List.of());
        var f=g.rehearsal(distance/2);
        assertEquals(60,f.secondsLeft(),1);
        assertEquals(distance/2,g.uniqueMetres(),9);
        assertEquals(distance/2,g.rehearsal(0).along(),1);
        var last=g.rehearsal(distance);
        assertTrue(last.finished());assertEquals(0,last.secondsLeft());
        assertEquals(distance,g.uniqueMetres(),9);
    }

    private static final String SNAP="""
        {"checked":1000000,"gridThrough":999900,"rank":8,"members":2,"total":4444,
         "cells":[[43.34,-80.34]],
         "others":[{"name":"Rivals","color":"#012DEF","cells":[[43.38,-80.32],[43.34,-80.32]]}],
         "changes":{"since":913600,"gap":false,"gained":[],"lost":[[43.38,-80.32]]},
         "north":{"cells":[[48,-81]],"others":[],
            "changes":{"since":913600,"gap":false,"gained":[[48,-81]],"lost":[]}}}
        """;
    private static final String HIST="""
        {"version":1,"clubs":[["Royal City Recon"],["Rivals"]],"frames":[
           {"at":905000,"edits":[[21694016,0]],"gap":false},
           {"at":1000000,"edits":[[21694016,1],[-24004050,0]],"gap":false}]}
        """;
    @Test public void observedLossBeforeHeldOrUnlisted() {
        var b=Game.read(SNAP,HIST);
        int loss=Cambridge.EIGHT.get(0),held=Cambridge.EIGHT.get(1),other=Cambridge.EIGHT.get(2);
        assertTrue(b.dayValid());
        assertEquals(4,b.owners().size());
        assertEquals(2,b.history().size());
        assertEquals(Game.RCR,b.history().get(loss).previous());
        assertTrue(b.losses().contains(loss));
        assertTrue(b.weight(loss)>b.weight(other));assertTrue(b.weight(other)>b.weight(held));
        assertTrue(b.ours(held));assertFalse(b.ours(other));
        assertTrue(b.gains().contains(new P(48.01,-80.99).key()));
    }
    @Test public void takeAndHoldUseRealOwnersAndPreferNearbyChanges() {
        var b=Game.read(SNAP,HIST);
        var cells=new ArrayList<>(Cambridge.EIGHT);
        int lost=cells.get(0),mine=cells.get(1),other=cells.get(2);
        cells.add(new P(48.01,-80.99).key());
        var origin=new P(43.356,-80.31);
        assertEquals(List.of(lost,other),b.nearby(origin,cells,List.of(),Game.Focus.TAKE));
        assertEquals(List.of(mine),b.nearby(origin,cells,List.of(),Game.Focus.HOLD));
        assertEquals(List.of(other),b.nearby(origin,cells,List.of(lost),Game.Focus.TAKE));
        assertEquals(Integer.valueOf(other),b.nearby(origin,cells,List.of(),Game.Focus.NEARBY).get(0));
        assertEquals(8,b.nearby(origin,cells,List.of(),Game.Focus.NEARBY).size());
        assertTrue(b.nearby(origin,cells,List.of(mine),Game.Focus.HOLD).isEmpty());
    }
    @Test public void staleHistoryAndGapsAreNotTreatedAsChanges() {
        var b=Game.read(SNAP.replace("\"gap\":false","\"gap\":true"),HIST.replace("1000000","999999"));
        assertFalse(b.dayValid());assertTrue(b.gains().isEmpty());assertTrue(b.losses().isEmpty());
        assertTrue(b.history().isEmpty());assertEquals(0,b.historyStart());
        var reset=Game.read(SNAP,HIST.replace("\"gap\":false","\"gap\":true"));
        assertTrue(reset.history().isEmpty());
        assertTrue(Game.read(SNAP,"invalid").history().isEmpty());
    }
    @Test public void rejectConflictingAndMisalignedOwnership() {
        assertThrows(IllegalArgumentException.class,()->Game.read(SNAP.replace("43.38","43.381"),null));
        assertThrows(IllegalArgumentException.class,()->Game.read(SNAP.replace("43.34,-80.34","43.38,-80.32"),null));
    }
}
