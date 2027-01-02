package org.canadaverse.rcr;

import org.junit.Test;

public final class MeshSessionTest {
    @Test public void companionPushesOnly() { MeshChecks.meshCore(); }
    @Test public void verifiedPublicChannelOnly() { MeshChecks.setupGates(); }
    @Test public void freshBroadcastsOnly() { MeshChecks.meshtastic(); }
    @Test public void malformedAndBounded() { MeshChecks.limits(); }
    @Test public void onlyFullFreshCompanionAdverts() { MeshChecks.companionReports(); }
    @Test public void onlyMatchingLivePositions() { MeshChecks.publicPositions(); }
    @Test public void strictPublicPolicy() { MeshChecks.reportPolicy(); }
    @Test public void noCrossWindowMatches() { MeshChecks.reportWindows(); }
}
