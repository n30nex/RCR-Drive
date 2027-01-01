package org.canadaverse.rcr;

import com.graphhopper.GraphHopper;
import com.graphhopper.config.CHProfile;
import com.graphhopper.config.Profile;
import com.graphhopper.routing.util.EncodingManager;

public final class RoadGraph {
    public static final String PROFILE = "drive";
    private RoadGraph() {}
    public static void configure(GraphHopper hopper) {
        hopper.setEncodingManager(EncodingManager.create("car|turn_costs=true"));
        hopper.setProfiles(new Profile(PROFILE).setVehicle("car").setWeighting("fastest").setTurnCosts(true));
        hopper.getCHPreparationHandler().setDisablingAllowed(true).setCHProfiles(new CHProfile(PROFILE));
    }

    public static GraphHopper open(String path) {
        GraphHopper h=new GraphHopper().forMobile();
        configure(h);
        h.setAllowWrites(false);
        if (!h.load(path)) throw new IllegalStateException("Cannot load roads");
        return h;
    }
}
