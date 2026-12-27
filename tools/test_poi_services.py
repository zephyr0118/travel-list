"""Run offline with python -m unittest discover -s tools -p test_poi_services.py."""
import unittest

from poi_services import AdministrativeClaims, rail_exclusion


class PublicTransportTest(unittest.TestCase):
    def test_positive_and_negative_service_tags(self):
        active={"railway":"station","public_transport":"station","train":"yes"}
        self.assertEqual("",rail_exclusion(active))
        for field,value in (("abandoned:railway","station"),("construction:railway","station"),
                            ("railway:traffic_mode","freight"),("public_transport","no"),
                            ("passenger","no"),("status","disused"),("access","employees"),
                            ("name","东城站（预留）"),("name","河畔站（建设中）")):
            with self.subTest(field=field,value=value):
                self.assertTrue(rail_exclusion(dict(active,**{field:value})))

    def test_transport_mode_is_not_implicit_service_status(self):
        self.assertEqual("",rail_exclusion({"station":"subway","train":"no","subway":"yes"}))
        self.assertEqual("",rail_exclusion({"railway":"station","name":"建设中路站"}))

    def test_unique_explicit_city_and_compatible_hierarchy(self):
        areas=AdministrativeClaims([
            "r1\t5\t清水市\t清水市\t江北省\t31.00\t120.00",
            "r2\t6\t青石区\t清水市\t江北省\t31.02\t120.00",
            "r3\t6\t青石区\t西山市\t湖西省\t29.20\t121.01",
            "r4\t5\t西山市\t西山市\t湖西省\t29.10\t121.00",
        ])
        base={"addr:city":"清水","addr:province":"江北"}
        self.assertEqual((None,1,None),areas.match(base,120.00,31.01))
        self.assertEqual((2,1,None),areas.match(dict(base,**{"addr:district":"青石区"}),120.00,31.01))
        self.assertIsNone(areas.match({},120.00,31.01))
        self.assertIsNone(areas.match({"addr:city":"青石区"},120.00,31.01))
        self.assertIsNone(areas.match(dict(base,**{"addr:province":"湖西"}),120.00,31.01))
        self.assertIsNone(areas.match(dict(base,**{"addr:district":"未知区"}),120.00,31.01))
        self.assertIsNone(areas.match(dict(base,**{"addr:country":"Other"}),120.00,31.01))
        self.assertIsNone(areas.match(base,121.10,29.15))


if __name__=="__main__":
    unittest.main()
