package org.canadaverse.rcr;

import java.io.IOException;
import org.junit.Test;

public class AircraftTest {
    @Test public void rejectsBadParityAndDecodesFields() { AircraftVectors.parityAndFields(); }
    @Test public void pairsOnlyCompatibleAirbornePositions() { AircraftVectors.positions(); }
    @Test public void handsOffOnlyFreshInWindowPairs() { AircraftVectors.livePositions(); }
    @Test public void handlesFragmentedAndNoisyIq() throws IOException { AircraftVectors.samples(); }
    @Test public void stopsWithoutLosingCompleteResults() throws Exception { AircraftVectors.lifecycle(); }
    @Test public void boundsHistoryAndWritesSbs() throws IOException { AircraftVectors.boundAndExport(); }
}
