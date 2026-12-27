"""Local checks for the redistributable image inventory. No web requests."""
import csv
import datetime as dt
import hashlib
from pathlib import Path
from urllib.parse import unquote, urlsplit
import unittest


ASSETS = Path(__file__).resolve().parents[1]/"app/src/main/assets"


def rows(file):
    with file.open(encoding="utf8", newline="") as src:
        return list(csv.DictReader(src, delimiter="\t", quoting=csv.QUOTE_NONE))


def name(value):
    return unquote(value).replace("_", " ").casefold()


class AuditedPictures(unittest.TestCase):
    def test_credits_match_the_shipped_bytes_and_exact_file_pages(self):
        folder = ASSETS/"covers61"
        images = {f.name for f in folder.glob("*.jpg")}
        identities = set()
        for row in rows(folder/"CREDITS.tsv"):
            self.assertRegex(row["entity"], r"^[Qnwr][1-9]\d*$")
            if not row["entity"].startswith("Q"):
                self.assertEqual(row["entity"], row["place_id"])
            if row["year"]:
                self.assertRegex(row["year"], r"^(?:19|20)\d{2}$")
            self.assertRegex(row["place_id"], r"^[Qnwr][1-9]\d*$")
            self.assertRegex(row["source_id"], r"^M[1-9]\d*$")
            self.assertRegex(row["original_sha1_by_commons"], r"^[0-9a-f]{40}$")
            self.assertNotIn(row["place_id"], identities)
            identities.add(row["place_id"])
            file = row["entity"]+".jpg"
            images.remove(file)
            data = (folder/file).read_bytes()
            self.assertTrue(data.startswith(b"\xff\xd8") and data.endswith(b"\xff\xd9"))
            self.assertEqual(hashlib.sha256(data).hexdigest(), row["thumbnail_sha256"])
            self.assertEqual(int(row["bytes"]), len(data))
            self.assertGreaterEqual(min(int(row["width"]), int(row["height"])), 300)
            for k in ("author", "title", "subject", "locality", "modifications"):
                self.assertTrue(row[k].strip())
            self.assertRegex(row["license"], r"^CC BY(?:-SA)? (?:2\.0|2\.5|3\.0|4\.0)$")
            license_path = row["license"].split()[1].lower()
            self.assertEqual(row["license_url"], "https://creativecommons.org/licenses/"+license_path+"/"+
                             row["license"].split()[-1]+"/")
            self.assertTrue(row["source"].startswith("https://commons.wikimedia.org/wiki/File:"))
            self.assertEqual(name(row["source"].split("File:")[1]), name(row["title"]))
            thumb = urlsplit(row["source_thumbnail_url"])
            self.assertEqual((thumb.scheme, thumb.hostname), ("https", "thumb.wikimedia.org"))
            self.assertEqual(name(thumb.path.split("/")[-2]), name(row["title"]))
            self.assertIsNotNone(dt.datetime.fromisoformat(row["checked_utc"]).tzinfo)
        self.assertTrue(identities)
        self.assertFalse(images)

    def test_reviews_reference_only_public_fingerprints(self):
        covers = rows(ASSETS/"covers61/CREDITS.tsv")
        seen = set()
        for row in rows(ASSETS/"cities/photo61.tsv"):
            self.assertRegex(row["source_id"], r"^M[1-9]\d*$")
            self.assertRegex(row["original_sha1"], r"^[0-9a-f]{40}$")
            self.assertRegex(row["thumbnail_sha256"], r"^[0-9a-f]{64}$")
            self.assertIsNotNone(dt.date.fromisoformat(row["reviewed_utc"]))
            self.assertIn(row["reason"], {"ARTWORK", "DETAIL", "DISTANT", "FACILITY", "HISTORIC",
                                          "MONUMENT", "OBJECT", "OFFSITE", "PORTRAIT", "ROAD", "SIGN"})
            if row["reason"] == "PORTRAIT":
                self.assertEqual(row["subject"], "*")
            else:
                self.assertRegex(row["subject"], r"^[Qnwr][1-9]\d*$")
            key = row["subject"], row["original_sha1"]
            self.assertNotIn(key, seen)
            seen.add(key)
            for cover in covers:
                if row["subject"] in ("*", cover["place_id"], cover["entity"]):
                    self.assertNotEqual(cover["original_sha1_by_commons"], row["original_sha1"])
                    self.assertNotEqual(cover["thumbnail_sha256"], row["thumbnail_sha256"])
        self.assertTrue(seen)


if __name__ == "__main__":
    unittest.main()
