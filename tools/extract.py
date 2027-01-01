"""Select public car roads, turn restrictions and cartographic features from Geofabrik."""
import argparse
import datetime
import json
from pathlib import Path

import osmium as osm

regions = {
    "grand": (-81.00, 42.79, -79.55, 43.82),
    "barrie": (-80.13, 44.15, -79.40, 44.66),
    "cambridge": (-80.62, 43.25, -80.10, 43.62),
    "ontario": (-95.17, 41.64, -74.25, 56.9),
}
roads = set("motorway motorway_link trunk trunk_link primary primary_link secondary secondary_link tertiary tertiary_link residential living_street unclassified".split())
blocked = set("no private customers destination forestry agricultural delivery permit emergency military permissive residents".split())


def public_road(tags):
    if tags.get("highway") not in roads or tags.get("area") == "yes":
        return False
    if any(tags.get(key) in blocked for key in ("motorcar", "motor_vehicle", "vehicle", "access")):
        return False
    if any(tags.get(key + ":conditional") for key in ("motorcar", "motor_vehicle", "vehicle", "access")):
        return False
    return tags.get("construction") is None and tags.get("winter_road") != "yes"


def run():
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("region", choices=regions)
    parser.add_argument("dest", type=Path)
    args = parser.parse_args()
    out = args.dest
    out.mkdir(parents=True, exist_ok=True)
    west, south, east, north = regions[args.region]
    way_ids = set()
    count = restrictions = 0
    places = []
    # A disk-backed sparse index also works for bigger extracts. Avoid building a
    # dense array indexed by the highest worldwide OSM node number.
    stream = osm.FileProcessor(str(args.source)).with_locations("sparse_mem_array")
    stream = stream.with_filter(osm.filter.KeyFilter("highway", "type", "natural", "waterway", "leisure", "place", "landuse"))
    with osm.BackReferenceWriter(out / "region.osm.pbf", args.source, overwrite=True, remove_tags=False) as sink:
        for obj in stream:
            tags = obj.tags
            if obj.is_node():
                if tags.get("place") in ("city", "town", "village", "suburb", "hamlet", "neighbourhood") and tags.get("name"):
                    if west <= obj.lon <= east and south <= obj.lat <= north:
                        places.append([tags["name"], round(obj.lat, 6), round(obj.lon, 6), tags["place"]])
            elif obj.is_way():
                road = public_road(tags)
                if not (road or tags.get("natural") in ("water", "wood") or tags.get("leisure") == "park"
                        or tags.get("waterway") in ("river", "canal") or tags.get("landuse") in ("forest", "industrial")):
                    continue
                if not any(n.location.valid() and west <= n.lon <= east and south <= n.lat <= north for n in obj.nodes):
                    continue
                if not road and tags.get("highway"):
                    continue
                sink.add(obj)
                if road:
                    way_ids.add(obj.id)
                count += 1
            elif obj.is_relation() and tags.get("type", "").startswith("restriction"):
                members = [m.ref for m in obj.members if m.type == "w"]
                if members and all(m in way_ids for m in members):
                    sink.add(obj)
                    restrictions += 1
    date = stream.header.get("osmosis_replication_timestamp") or datetime.datetime.fromtimestamp(
        args.source.stat().st_mtime, datetime.timezone.utc).date().isoformat()
    meta = dict(region=args.region, bounds=regions[args.region], date=date, ways=count, roads=len(way_ids), restrictions=restrictions)
    print(meta, "named places", len(places))
    (out / "places.json").write_text(json.dumps(places, ensure_ascii=False), encoding="utf8")
    (out / "region.json").write_text(json.dumps(meta), encoding="utf8")


if __name__ == "__main__":
    run()
