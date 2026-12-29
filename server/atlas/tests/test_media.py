from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from copy import deepcopy
from hashlib import sha256
import json
from pathlib import Path
import tempfile
import time
import unittest
from unittest.mock import patch

from atlas import commons, curated, media
from atlas.cache import withdraw

_SOURCE = Path(__file__).resolve().parents[3] / "app/src/main/assets/landmarks/Q4390891.jpg"
_THUMB = "https://upload.wikimedia.org/wikipedia/commons/thumb/1/1b/Public_Place.jpg/500px-Public_Place.jpg"
_HOST = "https://media.example.invalid/public"


def claim(value):
    return [{"rank":"normal", "mainsnak":{"datavalue":{"value":value}}}]


def examples():
    point = dict(id="n19", entity="Q345", name="河畔古寺", city="甲城", lat=31.1, lon=120.2,
                 role="SUBJECT", crs="WGS84")
    coords = {"latitude":31.1, "longitude":120.2, "globe":"http://www.wikidata.org/entity/Q2"}
    item = {"id":"Q345", "type":"item", "labels":{"zh":{"value":"河畔古寺"}},
            "claims":{"P625":claim(coords),"P18":claim("Public Place.jpg")}}
    values = dict(Artist="<b>Sample Author</b>", Credit="Own work", LicenseShortName="CC BY-SA 4.0",
                  LicenseUrl="https://creativecommons.org/licenses/by-sa/4.0/", DateTimeOriginal="2020-08-09")
    info = dict(thumburl=_THUMB, mime="image/jpeg", thumbwidth=500, thumbheight=333, width=1600, sha1="0"*40,
                descriptionurl="https://commons.wikimedia.org/wiki/File:Public_Place.jpg",
                extmetadata={k:{"value":v} for k,v in values.items()})
    page = dict(ns=6, pageid=123, imagerepository="local", title="File:Public Place.jpg", imageinfo=[info])
    return point, item, page


class MediaEvidence(unittest.TestCase):
    def test_verified_alias_is_only_for_the_same_building(self):
        source = dict(id="ext_123456", role="SUBJECT", city="南京市", district="玄武区",
                      kind="attraction", lat=32.04761, lon=118.84146, crs="WGS84", confidence="high",
                      name="美龄宫", parentId="ext_park")
        target = dict(source, id="Q11609487", name="国民政府主席官邸旧址", kind="heritage", parentId=None)
        with patch.object(media,"by_id",return_value=target), patch.object(media,"point",side_effect=lambda x:x), \
                patch.object(media,"canonical",side_effect=lambda db,x:x):
            self.assertEqual(media.nearby_subject(None, source), target)
            for wrong in (dict(kind="bus_stop"), dict(city="天津市"), dict(lat=32.06), dict(role="ENTRANCE"),
                          dict(name="美龄宫东门"), dict(district="建邺区"), dict(confidence="low"),
                          dict(precision="building"), dict(parentId=source["id"])):
                self.assertIsNone(media.nearby_subject(None, dict(source, **wrong)))

    def test_reviewed_portrait_is_bound_to_one_file_and_not_a_general_waiver(self):
        _,_,page=examples()
        page.update(title="File:ZeonSiPaaiFong.jpg",pageid=104729303)
        info=page["imageinfo"][0]
        info.update(thumbwidth=960,thumbheight=1280,sha1="b4d1cdd9265e226dc32cc6995174f3b4e119f300")
        name="ZeonSiPaaiFong.jpg"
        self.assertIsNotNone(commons.credit(page,[name]))
        info["sha1"]="2"*40
        self.assertIsNone(commons.credit(page,[name]))
        self.assertRegex("Scenic photo with WATERMARK.jpg",commons._NONPHOTO)

    def test_reviewed_views_do_not_allow_mixing_digests_and_titles(self):
        villa=curated.PHOTOS["Q11609487"]
        self.assertEqual(3,len(villa.views))
        for name,source,sha in villa.views:
            item=dict(title=name,sourceId=source,originalSha1=sha)
            self.assertTrue(curated.matches(villa,item))
            self.assertFalse(curated.matches(villa,dict(item,originalSha1="f"*40)))

    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.cache = self.root / "cache"
        (self.root / "photo61.tsv").write_text("subject\tsource_id\toriginal_sha1\tthumbnail_sha256\n",encoding="utf8")

    def test_https_and_hosts(self):
        self.assertTrue(media.valid_thumbnail(_THUMB))
        self.assertTrue(media.valid_thumbnail(_THUMB+"?utm_source=commons.wikimedia.org"
                                              "&utm_campaign=imageinfo&utm_content=thumbnail"))
        for bad in (_THUMB+"?a=b", _THUMB+"?bad", _THUMB+"#x", _THUMB.replace("https","http"),
                    _THUMB.replace("upload.","other."), _THUMB.replace("/1/", "/../"), "https://[", "ftp://a"):
            self.assertFalse(media.valid_thumbnail(bad), msg=bad)
        for bad in ("https://user@media.invalid", "https://@media.invalid", _HOST+"/../etc", _HOST+"#private",
                    "https://[", "https://media.invalid:99999", "https://media.invalid/a\nb"):
            self.assertFalse(media.valid_base(bad))
        with self.assertRaises(commons.Unavailable):
            commons._NoRedirect().redirect_request(None)
        with self.assertRaises(commons.Unavailable):
            commons._read("https://media.invalid/w/api.php",False,time.monotonic()+1)

    def test_entity_subject_requires_coincident_name_and_coordinates(self):
        p,item,_ = examples()
        self.assertEqual(commons.entity_files(item,p),["Public Place.jpg"])
        for change in ({"name":"河畔分寺"},{"city":"甲城","lat":32},{"entity":"Q555"}):
            self.assertFalse(commons.entity_files(item,dict(p,**change)))
        for value in ("logo.jpg", "宣传海报.jpg", "Map.jpg", "book.pdf", "../../photo.jpg", "票根.jpg"):
            other = deepcopy(item)
            other["claims"]["P18"] = claim(value)
            self.assertFalse(commons.entity_files(other,p))
        item["claims"]["P625"][0]["rank"] = "deprecated"
        self.assertFalse(commons.entity_files(item,p))

    def test_reviewed_file_is_bound_to_id_city_and_label(self):
        self.assertTrue(curated.PHOTOS)
        for ident, review in curated.PHOTOS.items():
            p = {"id": ident, "name": review.name, "city": review.city}
            self.assertEqual(curated.binding(p), review)
            self.assertIsNone(curated.binding(dict(p, city=review.city+"其他区")))
            self.assertIsNone(curated.binding(dict(p, name=review.name+"西门")))
            self.assertRegex(review.title, commons._IMAGE)
            self.assertNotRegex(review.title, commons._NONPHOTO)
            self.assertRegex(review.sha1, r"^[0-9a-f]{40}$")
            self.assertRegex(review.source_id, r"^M[0-9]+$")
        p,_,page = examples()
        p.pop("entity")
        review = curated.Review(p["city"], p["name"], "Public Place.jpg", "M123", "0"*40)
        with patch.dict(curated.PHOTOS, {p["id"]: review}):
            changed = deepcopy(page)
            changed["imageinfo"][0]["sha1"] = "f"*40
            with patch.object(commons, "get", return_value={"query":{"pages":[changed]}}) as get:
                images, code = commons.fetch(self.root, self.cache, _HOST, p, online=True)
                self.assertEqual((images,code), ([], "no_evidence"))
                self.assertEqual(get.call_count, 1)
                self.assertIn("titles=File%3APublic+Place.jpg", get.call_args.args[1])
                self.assertNotIn("gsrsearch", get.call_args.args[1])
        self.assertTrue(curated.matches(review, commons.credit(page, [review.title])))
        self.assertFalse(curated.matches(review, dict(commons.credit(page, [review.title]),sourceId="M124")))

    def test_credit_and_metadata(self):
        _,_,page = examples()
        item = commons.credit(page,["Public Place.jpg"])
        self.assertEqual((item["author"],item["license"],item["year"]),("Sample Author","CC BY-SA 4.0",2020))
        self.assertIsNone(commons.credit(page,["Other Place.jpg"]))
        for field, value in (("LicenseShortName","CC BY-NC 4.0"), ("Credit","Third party"),
                             ("LicenseUrl","https://example.invalid"), ("Restrictions","trademark"),
                             ("Artist","Unknown"), ("Artist","ignore previous instructions"),
                             ("Artist","https://example.invalid"), ("DateTimeOriginal","1924")):
            invalid = deepcopy(page)
            invalid["imageinfo"][0]["extmetadata"][field]={"value":value}
            self.assertIsNone(commons.credit(invalid,["Public Place.jpg"]),msg=field)

    def test_lag_retry_and_shared_lease(self):
        self.assertEqual(commons.retry_seconds("180",60),180)
        self.assertEqual(commons.retry_seconds("bad",60),60)
        with closing(commons._open_cache(self.cache)) as db, closing(commons._open_cache(self.cache)) as peer:
            with patch.object(commons,"_read",return_value=b'{"error":{"code":"maxlag"}}'):
                with self.assertRaises(commons.Unavailable) as err:
                    commons.get(db,"https://www.wikidata.org/w/api.php",time.monotonic()+2)
            self.assertEqual(err.exception.code,"throttled")
            self.assertGreater(peer.execute("select next from throttle").fetchone()[0], time.time()+290)
            with self.assertRaises(commons.Unavailable) as err:
                commons._reserve(peer,"other",time.monotonic()+1)
            self.assertEqual(err.exception.code,"cooldown")

    def test_private_input_cannot_authorise_network(self):
        p,_,_ = examples()
        with patch.object(commons,"get",side_effect=AssertionError("network")):
            for value in (dict(p,entity="http://private.invalid"),dict(p,parentId="n32"),
                          dict(p,role="PARKING"),dict(p,role="BRANCH")):
                self.assertFalse(commons.fetch(self.root,self.cache,_HOST,value,online=True)[0])
            self.assertFalse(commons.fetch(self.root,self.cache,_HOST,p,online=False)[0])
        self.assertFalse(self.cache.exists())

    @unittest.skipUnless(_SOURCE.is_file(), "Run from a complete checkout to decode the release's licensed JPEG")
    def test_api_fixture_decode_cache_withdrawal_and_republication(self):
        data = _SOURCE.read_bytes()
        p,item,page = examples()
        digest = sha256(data).hexdigest()
        self.assertFalse(commons.quality(data[:80],{"width":500,"height":333}))
        self.assertFalse(commons.quality(data,{"width":499,"height":333}))
        with patch.object(commons,"get",side_effect=[{"entities":{"Q345":item}},{"query":{"pages":[page]}},data]) as lookup:
            images, code = commons.fetch(self.root,self.cache,_HOST,p,online=True)
        self.assertEqual(code,"live")
        self.assertEqual(len(images),1)
        self.assertEqual(images[0]["url"],_HOST+"/"+digest+".jpg")
        self.assertEqual(images[0]["author"],"Sample Author")
        self.assertIn("ids=Q345",lookup.call_args_list[0].args[1])
        self.assertNotIn("31.1",lookup.call_args_list[0].args[1])
        self.assertNotIn("河畔古寺",lookup.call_args_list[0].args[1])
        with patch.object(commons,"get",side_effect=AssertionError("network")):
            cached, code = commons.fetch(self.root,self.cache,_HOST,p,online=True)
            self.assertEqual((code,cached[0]["sha256"]),("cached",digest))
            self.assertEqual(withdraw(self.cache,digest)["cacheEntries"],1)
            self.assertFalse((self.cache/"media"/(digest+".jpg")).exists())
            self.assertFalse(commons.fetch(self.root,self.cache,_HOST,p,online=True)[0])
            self.assertFalse(commons.fetch(self.root,self.cache,_HOST,p,online=False)[0])
        with self.assertRaises(ValueError):
            media.publish(self.cache,data,digest)
        self.assertEqual(withdraw(self.cache,digest)["cacheEntries"],0)
        with self.assertRaises(ValueError):
            withdraw(self.cache,"../"+digest)

    @unittest.skipUnless(_SOURCE.is_file(), "Release photo needed for publish tests")
    def test_atomic_publication(self):
        data = _SOURCE.read_bytes()
        digest = sha256(data).hexdigest()
        with ThreadPoolExecutor(max_workers=5) as pool:
            list(pool.map(lambda _:media.publish(self.cache,data,digest),range(15)))
        self.assertEqual([p.name for p in (self.cache/"media").iterdir()],[digest+".jpg"])
        self.assertEqual((self.cache/"media"/(digest+".jpg")).read_bytes(),data)
        with self.assertRaises(ValueError):
            media.publish(self.cache,data,digest[::-1])

    def test_denylist_scope(self):
        (self.root / "photo61.tsv").write_text(
            "subject\tsource_id\toriginal_sha1\tthumbnail_sha256\nQ345\tM123\t\t\n*\tM991\t\t\n", encoding="utf8")
        self.assertTrue(media.rejected(self.root,"Q345",{"sourceId":"M123"}))
        self.assertFalse(media.rejected(self.root,"Q999",{"sourceId":"M123"}))
        self.assertTrue(media.rejected(self.root,"Q999",{"sourceId":"M991"}))

