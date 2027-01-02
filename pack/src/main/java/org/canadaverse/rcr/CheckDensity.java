package org.canadaverse.rcr;

import java.nio.file.*;
import java.util.*;

/** Never feed field records into the simulation or print their locations. */
public final class CheckDensity {
    public static void main(String[] args) throws Exception {
        Path map=Path.of(args[1],"map");
        String date=com.google.gson.JsonParser.parseString(Files.readString(map.resolve("region.json")))
            .getAsJsonObject().get("date").getAsString().substring(0,10);
        var base=Density.map(Files.readString(map.resolve("districts.json")),date);
        if(base.size()<10)throw new AssertionError("Missing neighbourhood estimates");
        String file=System.getenv("RCR_CHECK_CSV");
        Density learned=base;
        if(file!=null && !file.isBlank()) {
            try(var input=Files.newInputStream(Path.of(file))) {
                var report=DriveCsv.analyze(input,null);
                long shared=report.areas().stream().filter(Density.Sample::shareable).count();
                System.out.printf("Rows %d, Wi-Fi %d, fixed candidates %d, Bluetooth %d, excluded %d, usable areas %d, shareable %d%n",
                    report.rows(),report.wifi(),report.fixed(),report.ble(),report.skipped(),report.areas().size(),shared);
                learned=base.withHistory(report.areas(),Map.of());
                for(boolean estimate:new boolean[]{true,false}){
                    var stats=report.areas().stream().filter(a->(base.strength(a.id())>=.45)==estimate)
                        .mapToDouble(Density.Sample::rate).summaryStatistics();
                    System.out.printf(Locale.ROOT,"High prior: %s, areas %d, mean rate %.3f%n",estimate,stats.getCount(),stats.getAverage());
                }
            }
        }
        try(var roads=new Roads(Path.of(args[0]).toFile())){
            for(Density model:new Density[]{base,learned}) {
                if(model==base && base==learned && file!=null) throw new AssertionError("Missing import");
                for(int budget:new int[]{10,20,40}) {
                    var options=new Planner(roads,null,model).plan(Cambridge.HESPELER,Cambridge.HESPELER,Cambridge.EIGHT,budget);
                    var longer=Objects.requireNonNull(options.more(),"No coverage route");
                    if(longer.unique()<=options.direct().unique() || longer.trip().seconds()>options.direct().trip().seconds()+budget*60)
                        throw new AssertionError("Coverage/budget failed");
                    for(var p:List.of(options.direct(),longer)){
                        var stats=model.stats(p);
                        System.out.printf(Locale.ROOT,"%s +%d: %ds %.1fkm %.1fkm unique; %d high areas, %.1fkm high streets%n",
                            model==base?"OSM":"Combined",budget,p.trip().seconds(),p.trip().meters()/1000,p.unique()/1000,
                            stats.values().stream().mapToInt(Density.Stats::zones).sum(),
                            stats.values().stream().mapToDouble(Density.Stats::metres).sum()/1000);
                        Check.replay(p,Cambridge.EIGHT);
                    }
                }
                if(base==learned) break;
            }
        }
    }
}
