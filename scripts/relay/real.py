import tempfile
import unittest
from service import Service, request


class Real(unittest.TestCase):
    def test_transfer(self):
        with tempfile.TemporaryDirectory() as data:
            with Service(data, 0, "-store", "new", "-relay-port", "8090") as app:
                def post(route, payload, member="peer"):
                    return request(app.port, "POST", "imports/" + route, payload, member=member)

                def add(title, member, append):
                    item, = post("search", {"title": title}, member)["items"]
                    return post("add", dict(item, append=append), member)

                rain = add("Rain", "peer", False)
                self.assertEqual(rain["lyrics"], "[00:00]雨")
                self.assertEqual(rain["member"], "peer")
                items = post("preview", {"input": "fixture"})["items"]
                self.assertEqual([i["matched"] for i in items], [True, False, False])
                post("add", {"title": "Rain", "append": True})
                cloud = add("Cloud", "peer", True)
                self.assertEqual(cloud["lyrics"], "")
                self.assertEqual(add("Sky", "demo", False)["member"], "demo")
                self.assertEqual(app.call("GET", "imports/playlist")["items"], [])
            with Service(data, 0, "-store", "open") as app:
                result = request(app.port, "GET", "imports/playlist", member="peer")
                self.assertEqual([i["id"] for i in result["items"]], [rain["id"], cloud["id"]])
                self.assertTrue(app.call("POST", "imports/preview", {"titles": ["Rain"]})["items"][0]["matched"])
                app.call("POST", "imports/search", {"title": "Sky"}, 409)


if __name__ == "__main__":
    unittest.main()
