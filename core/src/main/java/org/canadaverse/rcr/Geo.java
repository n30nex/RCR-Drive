package org.canadaverse.rcr;

import java.util.Locale;

/** Local metric projections are only used to measure nearby road segments, never to define the grid. */
public final class Geo {
    private Geo() {}
    public static final double LAT = 111195;
    public static double longitudeScale(double lat) { return LAT * Math.cos(Math.toRadians(lat)); }
    public static double clamp(double x) { return Math.max(0, Math.min(1, x)); }
    public record P(double lat, double lon) {
        public P {
            if (!(Math.abs(lat) <= 90 && Math.abs(lon) <= 180)) throw new IllegalArgumentException("Invalid coordinate");
        }
        public double distance(P b) {
            return Math.hypot((b.lat-lat)*LAT, (b.lon-lon)*longitudeScale((lat+b.lat)/2));
        }
        public P toward(P b, double t) {
            return new P(lat+(b.lat-lat)*t, lon+(b.lon-lon)*t);
        }
        public double bearing(P b) {
            return (Math.toDegrees(Math.atan2((b.lon-lon)*longitudeScale(lat), (b.lat-lat)*LAT))+360)%360;
        }
        public double projection(P a,P b) {
            double s = longitudeScale(lat);
            double x = (b.lon-a.lon)*s, y = (b.lat-a.lat)*LAT;
            return clamp(((lon-a.lon)*s*x+(lat-a.lat)*LAT*y)/Math.max(1e-10,x*x+y*y));
        }
        public int key() {
            return keyFromIndices((int)Math.floor(lat*50+1e-8), (int)Math.floor(lon*50+1e-8));
        }
        // Never include fixes in diagnostic strings, including Kotlin state dumps.
        @Override public String toString() { return "Point"; }
    }
    public static int keyFromIndices(int y, int x) { return 10000*y-x; }
    public static double south(int key) { return (key/10000)/50.; }
    public static double west(int key) { return -(key%10000)/50.; }
    public static P center(int key) { return new P(south(key)+.01,west(key)+.01); }
    public static double margin(int key, P p) {
        P c=center(key);
        return Math.min((.01-Math.abs(c.lat-p.lat))*LAT,(.01-Math.abs(c.lon-p.lon))*longitudeScale(c.lat));
    }
    public static String code(int k) { return String.format(Locale.ROOT,"%03d.%03d", (k/10000)%1000,k%1000); }
    public static double angle(double heading, double other) {
        return Math.abs((heading-other+540)%360-180);
    }
    /** Liang-Barsky clip to a WDG square. */
    public static double clipped(P a,P b,int key) {
        double y=south(key), x=west(key);
        double lo=0, hi=1;
        for (int j=0;j<2;j++) {
            double p=j==0?a.lon-x:a.lat-y;
            double v=j==0?b.lon-a.lon:b.lat-a.lat;
            if (Math.abs(v)<1e-12) {
                if (p<0 || p>=.02) return 0;
            } else {
                double t1=-p/v,t2=(.02-p)/v;
                lo=Math.max(lo,Math.min(t1,t2));
                hi=Math.min(hi,Math.max(t1,t2));
            }
        }
        return hi<=lo ? 0 : (hi-lo)*a.distance(b);
    }
}
