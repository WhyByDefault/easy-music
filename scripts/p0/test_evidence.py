import json
import unittest

from evidence import CASES, measurements, validate


class Evidence(unittest.TestCase):
    def test_search(self):
        timing = dict(n=100, errors=0, p95=1)
        group = [dict(rows=100000, seconds=2, bytes=100, sha256="a"*64)]
        group.extend(dict(timing, offset=i) for i in (0, 50000, 99980))
        group.extend(dict(timing, kind=k, hits=len(ids)*100, expected=len(ids)*100,
                          ordered=100, extra=0) for k, _, ids in CASES)
        group.extend(dict(timing, fuzzy=word, candidates=count, total=total, ordered=100)
                     for word, count, total in [("moonligt", 1, 1), ("冬夜不存在", 99991, 0),
                                                ("song", 99994, 99991)])
        group.append(dict(updateMs=1, delta=0))
        validate("search", group*3)
        for change in (dict(candidates=1), dict(total=1), dict(ordered=99), dict(errors=1), dict(p95=None)):
            bad = group.copy()
            bad[-2] = dict(bad[-2], **change)
            with self.assertRaises(ValueError):
                validate("search", group + bad + group)
        with self.assertRaises(ValueError):
            validate("search", group * 2 + group[:-2] + group[-1:])
        group[2]["offset"] = 0
        with self.assertRaises(ValueError):
            validate("search", group*3)

    def test_drivers(self):
        rows = [dict(binary=b, arch="arm", count=1000, seed=20261218, bytes=100, rssKiB=10,
                     storage=dict(integrity="ok", journal="wal", synchronous=2, busyMs=5000, engine="3"),
                     readyMs=1, writeMs=2, readMedianMs=1, sha256="a"*64, readMs=[1]*100, readP95Ms=1)
                for b in ("pure", "cgo", "cgo", "pure", "pure", "cgo")]
        validate("drivers", rows)
        log = ["go version", '{"requestId":"test","status":401,"code":"unauthorized"}']
        log.extend(map(json.dumps, rows))
        validate("drivers", list(measurements(log)))
        for broken in (log[:-1], log + ['{"failed":1}'], log + ['{"status":503}']):
            with self.assertRaises(ValueError):
                validate("drivers", list(measurements(broken)))
        for bad in (rows[:-1], [dict(rows[0], sha256="")] + rows[1:], [dict(rows[0], failed=1)] + rows[1:]):
            with self.assertRaises(ValueError):
                validate("drivers", bad)
