"""Regression checks for optional venue names. No network access."""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from poi_public_names import QUERIES, alternate, enrich, public, read_names, variant


def venue(qid, name, kind="temple", aliases="", image=""):
    return "\t".join([name, "30", "110", qid, kind, qid, "Category:Example", aliases, image])


def record(qid, label, lang="zh"):
    return {"site": {"value": "http://www.wikidata.org/entity/" + qid},
            "name": {"value": label, "xml:lang": lang}}


def snapshot(cache, labels, aliases):
    for filename, rows in (("public_labels.json", labels), ("public_aliases.json", aliases)):
        (cache/filename).write_text(json.dumps({"results": {"bindings": rows}}), encoding="utf8")


class PublicVenueNamesTest(unittest.TestCase):
    def test_scope_and_privacy_apply_to_every_source(self):
        for query in QUERIES.values():
            self.assertIn("wdt:P17 wd:Q148", query)
            self.assertIn("wdt:P625 ?point", query)
            self.assertIn("wdt:P131 ?parent", query)
            self.assertIn("FILTER NOT EXISTS", query)
            self.assertIn("wd:Q5 wd:Q3947 wd:Q11755880", query)
        with TemporaryDirectory() as directory:
            cache = Path(directory)
            snapshot(cache, [
                record("Q1", "大观博物馆"), record("Q1", "大观博物馆", "fr"),
                record("Q1", "私人住宅"), record("Q3", "Tel 0123456789", "en"),
                record("Q3", "某馆\u200b入口"), record("Q3", "West branch museum", "en"),
                record("Q4", "Museum of Example", "zh"), record("M5", "图像馆"),
            ], [])
            self.assertEqual({"Q1": {("zh", "大观博物馆")}}, read_names(cache/"public_labels.json"))

    def test_equal_length_does_not_make_a_label_a_script_variant(self):
        self.assertTrue(variant("风云博物馆", "風雲博物館"))
        self.assertTrue(variant("山門寺", "山门寺"))
        self.assertFalse(variant("江北博物馆", "山南博物馆"))
        self.assertFalse(variant("山门寺塔", "山门寺"))
        self.assertFalse(variant("古今艺术馆", "古今美术馆"))
        self.assertFalse(variant("南风", "南風"))

    def test_cannot_assert_a_branch_entrance_or_ancient_site(self):
        for title in ("古城博物馆西馆", "海边博物馆分院", "历史博物院新馆", "高山寺旧址",
                      "大湖公园南入口", "市立公园售票处", "明山堂故居", "故园酒店", "秋园停车场"):
            self.assertFalse(public(title), title)
        self.assertTrue(alternate("清辉", "清辉寺", "temple", "云城市", "海东区", set()))
        self.assertFalse(alternate("清辉", "清辉寺", "museum", "云城市", "海东区", set()))
        self.assertFalse(alternate("清辉寺", "清辉寺塔", "temple", "云城市", "海东区", set()))
        self.assertFalse(alternate("大湖", "大湖风景名胜区", "park", "云城市", "海东区", set()))

    def test_no_widening_a_district_or_replacing_it_with_a_neighbour(self):
        def names(primary, other):
            return alternate(primary, other, "museum", "云城市", "海东区", set())
        self.assertTrue(names("文史博物馆", "云城市文史博物馆"))
        self.assertTrue(names("文史博物馆", "海东文史博物馆"))
        self.assertFalse(names("文史博物馆", "山西文史博物馆"))
        self.assertFalse(names("海东区文史博物馆", "云城市文史博物馆"))
        self.assertFalse(names("海东区文史博物馆", "文史博物馆"))
        self.assertFalse(names("海东文史博物馆", "海西文史博物馆"))

    def test_latin_alias_retains_its_proper_name_and_all_content_tokens(self):
        def accepted(other):
            return alternate("海岸博物馆", other, "museum", "云城市", "海东区", {"The Coast Museum"})
        self.assertTrue(accepted("Museum of the Coast"))
        self.assertFalse(accepted("Museum of the Hills"))
        self.assertFalse(accepted("Old Coast Museum"))
        self.assertFalse(accepted("Museum"))
        self.assertFalse(accepted("the coast museum"))

    def test_matching_entity_and_official_name_both_required(self):
        original = venue("Q71", "山门寺", aliases="Hill Temple", image="Example.jpg")
        groups = {("山区", "云城市"): {original, venue("Q72", "云海")}}
        labels = [record("Q71", "山门寺"), record("Q71", "山門寺", "zh-hant"),
                  record("Q72", "山海"), record("Q99", "山门寺")]
        aliases = [record("Q71", "云城山门寺"), record("Q72", "云海寺"), record("Q99", "山区山门寺")]
        with TemporaryDirectory() as directory:
            cache = Path(directory)
            snapshot(cache, labels, aliases)
            result = enrich(groups, cache)
            rows = {line.split("\t")[3]: line for line in result[("山区", "云城市")]}
            expected = original.split("\t")
            expected[7] = "Hill Temple|云城山门寺|山門寺"
            self.assertEqual("\t".join(expected), rows["Q71"])
            self.assertEqual(venue("Q72", "云海"), rows["Q72"])
            self.assertEqual(2, len(rows))
            snapshot(cache, list(reversed(labels)), list(reversed(aliases)))
            self.assertEqual(result, enrich(groups, cache))

    def test_reject_shared_alias_across_sibling_districts_and_existing_names(self):
        groups = {("山北区", "云城市"): {venue("Q1", "山门寺"), venue("Q4", "云海")},
                  ("山南区", "云城市"): {venue("Q2", "山门寺"), venue("Q3", "云海寺")}}
        labels = [record("Q1", "山门寺"), record("Q2", "山门寺"), record("Q4", "云海")]
        aliases = [record("Q1", "云城山门寺"), record("Q2", "云城山门寺"), record("Q4", "云海寺")]
        with TemporaryDirectory() as directory:
            cache = Path(directory)
            snapshot(cache, labels, aliases)
            self.assertEqual(groups, enrich(groups, cache))

    def test_duplicate_public_identifiers_are_not_merged(self):
        with TemporaryDirectory() as directory:
            cache = Path(directory)
            snapshot(cache, [], [])
            with self.assertRaises(ValueError):
                enrich({("江南区", "云城市"): {venue("Q1", "文山"), venue("Q1", "山海")}}, cache)


if __name__ == "__main__":
    unittest.main()
