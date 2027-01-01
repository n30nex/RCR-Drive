package org.canadaverse.rcr;

import static org.canadaverse.rcr.Geo.*;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class Cambridge {
    private Cambridge() {}
    // Public crossroads, not a member's home. No personal origin is packaged with the app.
    public static final P HESPELER=new P(43.431257,-80.310842);
    public static final P GALT=new P(43.358941,-80.315329);
    // Public example: the eight perimeter cells of a three-by-three Cambridge grid.
    public static final List<Integer> EIGHT=Collections.unmodifiableList(Arrays.asList(
        new P(43.39,-80.31).key(),new P(43.35,-80.33).key(),new P(43.35,-80.31).key(),
        new P(43.35,-80.35).key(),new P(43.37,-80.35).key(),new P(43.39,-80.35).key(),
        new P(43.39,-80.33).key(),new P(43.37,-80.31).key()));
}
