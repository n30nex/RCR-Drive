"""Generate an offline ODbL regional vector map. All coordinates come from OSM."""
import gzip
import json
import sys
from pathlib import Path
from collections import defaultdict
import mercantile as m
import mapbox_vector_tile as vector
from mapbox_vector_tile.encoder import on_invalid_geometry_ignore
import osmium
from pmtiles.writer import write
from pmtiles.tile import zxy_to_tileid, Compression, TileType
import shapely as geom

classes = {"motorway": 4, "trunk": 4, "primary": 3, "secondary": 2, "tertiary": 1}
places = {"city": 7, "town": 9, "village": 10, "suburb": 11, "hamlet": 12, "neighbourhood": 13}


def features(region):
    for name, lat, lon, kind in json.loads((region / "places.json").read_text(encoding="utf8")):
        yield places[kind], "place", geom.Point(m.xy(lon, lat)), {"name": name, "rank": places[kind]}
    stream = osmium.FileProcessor(str(region / "region.osm.pbf")).with_locations("sparse_mem_array")
    for obj in stream.with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)):
        tags = obj.tags
        xy = [m.xy(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
        if len(xy) < 2:
            continue
        if "highway" in tags:
            kind = tags["highway"]
            rank = classes.get(kind.removesuffix("_link"), 0)
            props = {"rank": rank}
            if "name" in tags:
                props["name"] = tags["name"][:75]
            yield [12, 11, 10, 9, 7][rank], "road", geom.LineString(xy), props
        elif tags.get("waterway") in ["river", "canal"]:
            yield 9, "river", geom.LineString(xy), {}
        elif len(xy) > 3 and xy[0] == xy[-1]:
            shape = geom.Polygon(xy)
            if not shape.is_valid:
                shape = shape.buffer(0)
            if shape.area < 2500:
                continue
            kind = "water" if tags.get("natural") == "water" else "industrial" if tags.get("landuse") == "industrial" else "green"
            yield 8 if shape.area > 500000 else 11 if shape.area > 40000 else 13, kind, shape, {}


def main(region):
    info = json.loads((region / "region.json").read_text())
    bounds = info["bounds"]
    items = list(features(region))
    print("Map features", len(items))
    index = geom.STRtree([s for _, _, s, _ in items])
    with write(str(region / "roads.pmtiles")) as archive:
        for z in range(7, 14):
            jobs = {zxy_to_tileid(z, t.x, t.y):t for t in m.tiles(*bounds, z)}
            count = 0
            for ident, t in sorted(jobs.items()):
                rect = m.xy_bounds(t)
                layers = defaultdict(list)
                unit = (rect.right-rect.left)/4096
                extra = 100*unit
                mask = geom.box(rect.left-extra, rect.bottom-extra, rect.right+extra, rect.top+extra)
                for idx in index.query(mask):
                    start, layer, shape, props = items[idx]
                    if z < start:
                        continue
                    if layer != "place":
                        shape = geom.clip_by_rect(shape, *mask.bounds)
                        if shape.is_empty:
                            continue
                        shape = shape.simplify(unit*1.8, preserve_topology=False)
                    if shape.is_empty or shape.geom_type == "GeometryCollection":
                        continue
                    layers[layer].append({"geometry":shape, "properties":props})
                if not layers:
                    continue
                opts = {"quantize_bounds":tuple(rect), "on_invalid_geometry":on_invalid_geometry_ignore}
                data = vector.encode([{"name":k,"features":v} for k,v in layers.items()], default_options=opts)
                archive.write_tile(ident, gzip.compress(data, mtime=0))
                count += 1
            print("Zoom", z, count, "tiles")
        header = {"tile_type":TileType.MVT, "tile_compression":Compression.GZIP,
                  "min_lon_e7":round(bounds[0]*1e7), "min_lat_e7":round(bounds[1]*1e7),
                  "max_lon_e7":round(bounds[2]*1e7), "max_lat_e7":round(bounds[3]*1e7)}
        archive.finalize(header, {"name":"Royal City Recon", "attribution":"OpenStreetMap contributors",
                         "vector_layers":[{"id":k,"fields":{}} for k in ["green","water","industrial","river","road","place"]]})
    print((region / "roads.pmtiles").stat().st_size, "bytes")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
