import unittest

from evidence import CASES, validate


class Evidence(unittest.TestCase):
    def test_search(self):
        timing = dict(n=100, errors=0, p95=1)
        group = [dict(rows=100000, seconds=2, bytes=100, sha256="a"*64)]
        group.extend(dict(timing, offset=i) for i in (0, 50000, 99980))
        group.extend(dict(timing, kind=k, hits=len(ids)*100, expected=len(ids)*100,
                          ordered=100, extra=0) for k, _, ids in CASES)
        group.append(dict(updateMs=1, delta=0))
        validate("search", group*3)
        group[2]["offset"] = 0
        with self.assertRaises(ValueError):
            validate("search", group*3)

    def test_drivers(self):
        rows = [dict(binary=b, arch="arm", count=1000, seed=20261218, bytes=100, rssKiB=10,
                     storage=dict(integrity="ok", journal="wal", synchronous=2, busyMs=5000, engine="3"),
                     readyMs=1, writeMs=2, readMedianMs=1, sha256="a"*64, readMs=[1]*100, readP95Ms=1)
                for b in ("pure", "cgo", "cgo", "pure", "pure", "cgo")]
        validate("drivers", rows)
        for bad in (rows[:-1], [dict(rows[0], sha256="")] + rows[1:], [dict(rows[0], failed=1)] + rows[1:]):
            with self.assertRaises(ValueError):
                validate("drivers", bad)
