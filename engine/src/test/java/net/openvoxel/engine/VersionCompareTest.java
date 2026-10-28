package net.openvoxel.engine;

public class VersionCompareTest {
    static int fails = 0;
    static void c(String a, String b, int want) {
        int got = EngineVersion.compareCore(a, b);
        boolean ok = Integer.signum(got) == want;
        System.out.println((ok ? "  PASS " : "  FAIL ") + a + " vs " + b + " -> " + got);
        if (!ok) fails++;
    }
    public static void main(String[] args) {
        c("0.0.8-Debug", "0.0.8-Debug", 0);
        c("0.0.8-Debug", "0.0.7-Debug", 1);
        c("0.0.7-Debug", "0.0.8-Debug", -1);
        c("0.1.0-SNAPSHOT", "0.0.8-Debug", 1);
        c("1.0.0", "0.9.9-Alpha", 1);
        c("0.0.8-Debug", "0.0.8-Alpha", 0);   // same core, different build
        c("0.0.8-Debug", "", 1);              // garbage/old client -> newer server
        c("0.0.8-Debug", "unknown", 1);
        c("0.0.8-Debug", "0.0.8", 0);
        System.out.println(fails == 0 ? "ALL PASS" : fails + " FAILURES");
        if (fails > 0) System.exit(1);
    }
}
