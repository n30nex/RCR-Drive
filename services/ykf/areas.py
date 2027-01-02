"""YKF team coverage: WSGI, no device rows or individual trips in the schema."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import sqlite3
import time
from contextlib import contextmanager
from http import HTTPStatus

ROOT = "/api/rcr/v1/areas"
LIMIT = 196608
KEY = re.compile(r"rcr_[A-Za-z0-9_-]{43}")
DB = Path(os.environ.get("RCR_AREA_DB", "state/areas.sqlite3"))
SCHEMA = """
CREATE TABLE IF NOT EXISTS keys (
    digest TEXT PRIMARY KEY, write_access INTEGER NOT NULL,
    day INTEGER NOT NULL DEFAULT 0, sends INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS receipts (nonce TEXT PRIMARY KEY, checksum TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS areas (
    area INTEGER PRIMARY KEY, wifi INTEGER NOT NULL, ble INTEGER NOT NULL,
    windows INTEGER NOT NULL, rate_sum REAL NOT NULL, contributions INTEGER NOT NULL
);
"""


@contextmanager
def database():
    db = sqlite3.connect(DB, timeout=6)
    try:
        with db:
            yield db
    finally:
        db.close()


def digest(s):
    return hashlib.sha256(s.encode("ascii")).hexdigest()


def initialize():
    DB.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with database() as db:
        db.executescript(SCHEMA)
    os.chmod(DB, 0o600)


def issue(path, write):
    key = "rcr_" + secrets.token_urlsafe(32)
    with open(path, "x", encoding="ascii", opener=lambda p, f: os.open(p, f, 0o600)) as f:
        f.write(key + "\n")
    with database() as db:
        db.execute("INSERT INTO keys(digest,write_access) VALUES(?,?)", (digest(key), int(write)))
    return digest(key)[:12]


def strict_object(pairs):
    obj = dict(pairs)
    if len(pairs) != len(obj):
        raise ValueError("Duplicate fields")
    return obj


def decode(body):
    doc = json.loads(body, object_pairs_hook=strict_object)
    if type(doc) is not dict or doc.keys() != {"v", "nonce", "areas"}:
        raise ValueError()
    if type(doc["v"]) is not int or doc["v"] != 1 or not re.fullmatch("[0-9a-f]{32}", doc["nonce"]):
        raise ValueError()
    rows = doc["areas"]
    if type(rows) is not list or not 1 <= len(rows) <= 4096:
        raise ValueError()
    seen = set()
    for row in rows:
        if type(row) is not list or len(row) != 4 or any(type(i) is not int for i in row):
            raise ValueError()
        area, wifi, ble, windows = row
        if not (8558 <= area // 100000 < 8764 and 15910 < area % 100000 <= 16200):
            raise ValueError()
        if (area in seen or not 3 <= windows <= 8640 or not 0 <= wifi <= 250000 or
                not 0 <= ble <= 250000 or not 24 <= wifi + ble <= 300000):
            raise ValueError()
        seen.add(area)
    if sum(w + b for _, w, b, _ in rows) > 300000:
        raise ValueError()
    return doc["nonce"], sorted(rows)


def receive(db, actor, nonce, rows):
    checksum = digest(json.dumps(rows, separators=(",", ":")))
    # Lock before checking the receipt. A timeout or a concurrent retry cannot count twice.
    db.execute("BEGIN IMMEDIATE")
    saved = db.execute("SELECT checksum FROM receipts WHERE nonce=?", (nonce,)).fetchone()
    if saved:
        if saved[0] != checksum:
            return 409, {}
        return 200, {"ok": True, "areas": len(rows), "duplicate": True}
    day = int(time.time()) // 86400
    changed = db.execute("""UPDATE keys SET sends=CASE WHEN day=? THEN sends+1 ELSE 1 END,day=?
                            WHERE digest=? AND write_access=1 AND (day<>? OR sends<300)""",
                         (day, day, actor, day))
    if changed.rowcount != 1:
        return 429, {}
    db.execute("INSERT INTO receipts VALUES(?,?)", (nonce, checksum))
    db.executemany("""INSERT INTO areas VALUES(?,?,?,?,?,1)
        ON CONFLICT(area) DO UPDATE SET wifi=wifi+excluded.wifi,ble=ble+excluded.ble,
        windows=windows+excluded.windows,rate_sum=rate_sum+excluded.rate_sum,
        contributions=contributions+1""",
        ((a, w, b, t, min(1., w / (14 * t + 36))) for a, w, b, t in rows))
    return 200, {"ok": True, "areas": len(rows), "duplicate": False}


def handle(env):
    if env["PATH_INFO"] != ROOT or env.get("QUERY_STRING"):
        return 404, {}
    auth = env.get("HTTP_AUTHORIZATION", "")
    if not auth.startswith("Bearer ") or not KEY.fullmatch(auth[7:]):
        return 401, {}
    actor = digest(auth[7:])
    with database() as db:
        role = db.execute("SELECT write_access FROM keys WHERE digest=?", (actor,)).fetchone()
        if not role:
            return 401, {}
        method = env["REQUEST_METHOD"]
        if method == "GET":
            # No timestamps, raw counts, per-device history or per-trip lookups.
            rows = db.execute("""SELECT area,round(100*rate_sum/contributions)
                               FROM areas WHERE contributions >= 2 AND wifi>0 ORDER BY area""")
            return 200, {"ok": True, "v": 1, "write": bool(role[0]),
                         "areas": [[a, int(s)] for a, s in rows]}
        if method != "POST":
            return 405, {}
        if not role[0]:
            return 403, {}
        if env.get("CONTENT_TYPE", "").split(";")[0].strip().lower() != "application/json":
            return 415, {}
        size = int(env.get("CONTENT_LENGTH") or "0")
        if size < 1 or size > LIMIT:
            return 413, {}
        body = env["wsgi.input"].read(size)
        if len(body) != size:
            return 400, {}
        return receive(db, actor, *decode(body))


def application(env, start_response):
    try:
        status, doc = handle(env)
    except (ValueError, TypeError, KeyError, RecursionError, OverflowError):
        status, doc = 400, {}
    except sqlite3.Error:
        status, doc = 503, {}
    data = json.dumps(doc or {"ok": False}, separators=(",", ":")).encode()
    headers = [("Content-Type", "application/json"), ("Content-Length", str(len(data))),
               ("Cache-Control", "private, no-store"), ("X-Content-Type-Options", "nosniff")]
    if status == 429:
        headers.append(("Retry-After", "3600"))
    start_response(f"{status} {HTTPStatus(status).phrase}", headers)
    return [data]


if __name__ == "__main__":
    os.umask(0o077)
    p = argparse.ArgumentParser()
    cmds = p.add_subparsers(dest="command", required=True)
    cmds.add_parser("init")
    mint = cmds.add_parser("issue")
    mint.add_argument("output", type=Path)
    mint.add_argument("--read-only", action="store_true")
    revoke = cmds.add_parser("revoke")
    revoke.add_argument("prefix")
    args = p.parse_args()
    initialize()
    if args.command == "issue":
        print("Key ID (not secret):", issue(args.output, not args.read_only))
    elif args.command == "revoke":
        if not re.fullmatch("[a-f0-9]{12}", args.prefix):
            p.error("Expected the 12-character key ID")
        with database() as conn:
            removed = conn.execute("DELETE FROM keys WHERE substr(digest,1,12)=?", (args.prefix,))
            if removed.rowcount != 1:
                p.error("No unique match")
