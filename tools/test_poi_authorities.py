from pathlib import Path
import tempfile
import unittest

from poi_authorities import check_index, identity


class AuthorityTest(unittest.TestCase):
    def setUp(self):
        self.rows = [["r7", "6", "白石区", "云城市", "青江省", "24.9", "119.5",
                      "24", "119", "25", "120", "n9"]]
        self.tags = {
            "r7": {"name": "白石区", "type": "boundary", "boundary": "administrative",
                   "admin_level": "6", "wikidata": "Q8", "members": {"n9"}},
            "n9": {"name:zh": "白石区", "place": "district", "wikidata": "Q8",
                   "lat": 249000004, "lon": 1195000000},
        }

    def test_only_authority_with_its_own_centre_and_same_id(self):
        self.assertEqual([("r7", "n9", "Q8")], list(identity(self.rows, self.tags, set())))
        for ref in self.tags.keys():
            self.assertFalse(list(identity(self.rows, self.tags, {ref})))
        for ref, changes in [
            ("r7", {"boundary": "protected_area"}), ("r7", {"members": {"n99"}}),
            ("r7", {"admin_level": "5"}), ("r7", {"wikidata": "Q9"}),
            ("n9", {"name:zh": "白石县"}), ("n9", {"place": "suburb"}),
            ("n9", {"lat": 249000006}), ("n9", {"admin_level": "5"}),
            ("n9", {"wikidata": ""}), ("r7", {"wikidata": "Q8;Q9"}),
        ]:
            tags = dict(self.tags)
            tags[ref] = dict(tags[ref], **changes)
            self.assertEqual([], list(identity(self.rows, tags, set())), (ref, changes))

    def test_shared_centre_or_identifier_cannot_prove_an_address(self):
        rows = self.rows + [["r8", *self.rows[0][1:]]]
        self.assertFalse(list(identity(rows, self.tags, set())))
        tags = dict(self.tags, r8=dict(self.tags["r7"], members={"n11"}), n11=self.tags["n9"])
        rows[1][-1] = "n11"
        self.assertFalse(list(identity(rows, tags, set())))

    def test_rebuilt_index_rejects_unregistered_repeated_or_malformed_links(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)/"authority61.tsv"
            entry = "r7\tn9\tQ8\n"
            path.write_text(entry, encoding="ascii")
            self.assertEqual(1, check_index(path, self.rows, set()))
            with self.assertRaises(ValueError):
                check_index(path, self.rows, {"n9"})
            for raw in ("", entry+entry, "r7\tn9\tQ0\n", "r8\tn9\tQ1\n", "r7\tn8\tQ2\n"):
                path.write_text(raw, encoding="ascii")
                with self.assertRaises(ValueError):
                    check_index(path, self.rows, set())


if __name__ == "__main__":
    unittest.main()
