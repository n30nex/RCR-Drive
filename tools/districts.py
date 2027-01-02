"""Derive coarse land-use priors from OSM. No drive files, building IDs or site pins."""
import argparse
from collections import defaultdict
import json
import math
from pathlib import Path

import osmium as osm


def kind(tags):
    building = tags.get("building")
    if building in ("apartments", "condominium", "condos", "dormitory"):
        return 0
    if (building in ("retail", "commercial", "supermarket") or tags.get("shop") in
            ("mall", "supermarket", "department_store") or tags.get("landuse") == "retail"):
        return 1
    if tags.get("amenity") == "parking" and tags.get("access") not in ("private", "no"):
        return 2
    return None


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("map", type=Path)
    args = parser.parse_args()
    meta = json.loads((args.map / "region.json").read_text())
    west, south, east, north = meta["bounds"]
    stream = osm.FileProcessor(str(args.source)).with_locations("sparse_mem_array")
    stream = stream.with_filter(osm.filter.KeyFilter("building", "amenity", "shop", "landuse"))
    counts = defaultdict(lambda: [0, 0, 0])
    date = stream.header.get("osmosis_replication_timestamp")
    if date and date != meta["date"]:
        raise ValueError("Use the same OSM snapshot as the road pack")
    for obj in stream:
        if not obj.is_way() and not obj.is_node():
            continue
        k = kind(obj.tags)
        if k is None:
            continue
        if obj.is_way():
            if not obj.is_closed() or len(obj.nodes) < 4:
                continue
            first = obj.nodes[0].location
            if not first.valid() or not (west <= first.lon < east and south <= first.lat < north):
                continue
            pts = [(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
            x, y = (sum(v) / len(pts) for v in zip(*pts))
        else:
            x, y = obj.lon, obj.lat
        if west <= x < east and south <= y < north:
            counts[math.floor(y * 200) * 100000 - math.floor(x * 200)][k] += 1

    # Parking only contributes near retail. No private driveways or lots enter the car graph.
    areas = []
    for area, (apartments, retail, lots) in sorted(counts.items()):
        if apartments + retail == 0:
            continue
        lots = min(retail, lots)
        weight = min(100, 23 * apartments + 14 * retail + 8 * lots)
        label = "housing" if apartments * 23 > retail * 14 + 8 * lots else "plaza" if lots else "shops"
        areas.append([area, weight, label])
    result = dict(version=1, date=meta["date"], areas=areas)
    (args.map / "districts.json").write_text(json.dumps(result, separators=(",", ":")) + "\n", encoding="utf-8")
    print(len(areas), "coarse areas;", sum(a[1] >= 45 for a in areas), "high-density estimates")


if __name__ == "__main__":
    main()
