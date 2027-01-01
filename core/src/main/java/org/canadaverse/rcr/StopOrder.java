package org.canadaverse.rcr;

import java.util.*;

/** Directed times, including different origin and destination. Row 0 is start, n+1 is finish. */
final class StopOrder {
    static final int INF=100_000_000;
    static List<Integer> solve(int[][] times) {
        int n=times.length-2;
        return n<=10 ? exact(times,n) : insertion(times,n);
    }

    private static List<Integer> exact(int[][] costs,int n) {
        if(n==0) return Arrays.asList(0,1);
        int full=(1<<n)-1;
        int[][] best=new int[full+1][n],prev=new int[full+1][n];
        for(int[] row:best) Arrays.fill(row,INF);
        for(int i=0;i<n;i++) best[1<<i][i]=costs[0][i+1];
        for(int mask=1;mask<=full;mask++) {
            for(int i=0;i<n;i++) {
                if(best[mask][i]>=INF) continue;
                for(int j=0;j<n;j++) {
                    if((mask&(1<<j))!=0) continue;
                    int next=mask|(1<<j), score=best[mask][i]+costs[i+1][j+1];
                    if(score<best[next][j]) {
                        best[next][j]=score;
                        prev[next][j]=i;
                    }
                }
            }
        }
        int pos=-1,minimum=INF;
        for(int j=0;j<n;j++) {
            int score=best[full][j]+costs[j+1][n+1];
            if(score<minimum){ minimum=score;pos=j; }
        }
        if(pos<0) throw new Roads.NoRoute("No connected road route through all squares.");
        List<Integer> order=new ArrayList<>();
        order.add(n+1);
        for(int mask=full;mask!=0;) {
            order.add(pos+1);
            int last=pos;
            pos=prev[mask][pos];
            mask^=1<<last;
        }
        order.add(0);Collections.reverse(order);
        return order;
    }

    private static List<Integer> insertion(int[][] costs,int n) {
        var result=new ArrayList<>(Arrays.asList(0,n+1));
        var pending=new ArrayList<Integer>();
        for(int i=1;i<=n;i++) pending.add(i);
        while(!pending.isEmpty()) {
            int delta=INF,where=-1,what=-1;
            for(int j:pending) for(int k=1;k<result.size();k++) {
                int a=result.get(k-1),b=result.get(k);
                if(costs[a][j]>=INF || costs[j][b]>=INF) continue;
                int extra=costs[a][j]+costs[j][b]-costs[a][b];
                if(extra<delta) { where=k; what=j; delta=extra; }
            }
            if(where==-1) throw new Roads.NoRoute("These squares do not share a connected road route.");
            result.add(where,what);pending.remove(Integer.valueOf(what));
        }
        return result;
    }
}
