import concurrent.futures
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
import areas


class TestService(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        areas.DB = self.root / "test.sqlite3"
        areas.initialize()
        self.prefix = areas.issue(self.root / "member", True)
        areas.issue(self.root / "reader", False)
        self.key = (self.root / "member").read_text().strip()
        self.reader = (self.root / "reader").read_text().strip()
        self.doc = {"v": 1, "nonce": "a"*32, "areas": [[867216028, 114, 32, 10]]}

    def call(self, doc=None, key=None, **opts):
        data = json.dumps(doc).encode() if doc else b""
        env = {"REQUEST_METHOD": "POST" if doc else "GET", "PATH_INFO": areas.ROOT,
               "HTTP_AUTHORIZATION": "Bearer " + (self.key if key is None else key),
               "wsgi.input": io.BytesIO(data), "CONTENT_LENGTH": str(len(data)),
               "CONTENT_TYPE": "application/json"}
        env.update(opts)
        response = []
        raw = areas.application(env, lambda code, headers: response.append((int(code[:3]), dict(headers))))
        self.assertIn("no-store", response[0][1]["Cache-Control"])
        return response[0][0], json.loads(raw[0])

    def test_roles(self):
        for key in ["", "x", "rcr_" + "!"*43, "rcr_"+"Z"*43]:
            self.assertEqual(self.call(key=key)[0], 401)
        self.assertFalse(self.call(key=self.reader)[1]["write"])
        self.assertEqual(self.call(self.doc, self.reader)[0], 403)
        self.assertEqual(self.call(QUERY_STRING="token=test")[0], 404)
        self.assertEqual(self.call(REQUEST_METHOD="DELETE")[0], 405)
        self.assertEqual(self.call(self.doc, CONTENT_LENGTH="9999999")[0], 413)
        self.assertEqual(self.call(self.doc, CONTENT_TYPE="text/csv")[0], 415)
        self.assertEqual(self.call(self.doc, CONTENT_LENGTH="NaN")[0], 400)
        with areas.database() as db:
            db.execute("DELETE FROM keys WHERE substr(digest,1,12)=?", (self.prefix,))
        self.assertEqual(self.call()[0], 401)

    def test_private(self):
        for field in ("lat", "lon", "gps", "user", "email", "wifi_id", "apikey", "time", "trip"):
            self.assertEqual(self.call(dict(self.doc, **{field: 1}))[0], 400)
        for data in ([], [[867216029, 10, 0, 10]], [[867216029, 30, 2, 1]], self.doc["areas"]*2,
                     [[867216028, 30, False, 3]], [[0, 50, 10, 15]], [["abc"]], [[867216028, 40, 1, 6, 0]]):
            self.assertEqual(self.call(dict(self.doc, areas=data))[0], 400)
        self.assertEqual(self.call(self.doc)[0], 200)
        self.assertEqual(self.call()[1]["areas"], [])
        self.assertTrue(self.call(self.doc)[1]["duplicate"])
        self.assertEqual(self.call(dict(self.doc, areas=[[867216028, 150, 32, 10]]))[0], 409)
        self.assertEqual(self.call(dict(self.doc, nonce="b"*32, areas=[[867216028, 114, 990, 10]]))[0], 200)
        self.assertEqual(self.call(key=self.reader)[1]["areas"], [[867216028, 65]])
        self.assertNotIn(self.key.encode(), areas.DB.read_bytes())

    def test_strict_request_and_storage_boundaries(self):
        self.assertEqual(self.call(PATH_INFO="/")[0], 404)
        for raw in (b'{"v":1,"v":1}', b'{"not":"csv"}', b'\xff\x00', b'{"areas":['):
            status, _ = self.call(self.doc, **{"wsgi.input":io.BytesIO(raw),"CONTENT_LENGTH":str(len(raw))})
            self.assertEqual(status, 400)
        self.assertEqual(self.call(dict(self.doc, nonce="A"*32))[0], 400)
        self.assertEqual(self.call(dict(self.doc, nonce=None))[0], 400)
        with self.assertRaises(FileExistsError):
            areas.issue(self.root / "member", True)
        self.assertEqual((self.root / "member").read_text().strip(), self.key)
        with areas.database() as db:
            self.assertEqual(db.execute("SELECT count(*) FROM receipts").fetchone(), (0,))
            self.assertEqual(db.execute("SELECT count(*) FROM areas").fetchone(), (0,))
            self.assertEqual([r[1] for r in db.execute("PRAGMA table_info(receipts)")],["nonce", "checksum"])
            self.assertEqual([r[1] for r in db.execute("PRAGMA table_info(areas)")],
                             ["area", "wifi", "ble", "windows", "rate_sum", "contributions"])

    def test_concurrency(self):
        with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
            replies = list(pool.map(lambda _: self.call(self.doc), range(12)))
        self.assertEqual([x[0] for x in replies], [200]*12)
        self.assertEqual(sum(not x[1]["duplicate"] for x in replies), 1)
        with areas.database() as db:
            self.assertEqual(db.execute("SELECT wifi,ble,contributions FROM areas").fetchall(), [(114, 32, 1)])
            db.execute("UPDATE keys SET sends=300")
        self.assertEqual(self.call(dict(self.doc, nonce="b"*32))[0], 429)
        self.assertTrue(self.call(self.doc)[1]["duplicate"])


if __name__ == "__main__":
    unittest.main()
