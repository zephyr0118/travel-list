"""Reviewed 960px originals and the source pixels visible in Android's frames."""
import unittest
from unittest.mock import MagicMock, patch

from atlas import selection


def visible(hints, height, ratio):
    """Source rectangle under PhotoFraming's LTR bias with ContentScale.Crop."""
    i = 0 if ratio < 1.23 else 2 if ratio < 1.92 else 4
    w, h = min(960, height * ratio), min(height, 960 / ratio)
    x, y = (960 - w) * hints[i], (height - h) * hints[i + 1]
    return x, y, x + w, y + h


class ReviewedCrops(unittest.TestCase):
    def ranked(self, original, height, automatic=(.5, .5) * 3):
        # Isolate the crop decision from JPEG decoding and optional photo packs.
        photo = dict(originalSha1=original, width=960, height=height, sha256="0" * 64)
        features = (0, [.5, .5], 70, bytes(108), bytes(81))
        with patch.object(selection, "measured", return_value=features), \
                patch.object(selection, "framing", return_value=automatic):
            result, = selection.rank([photo], MagicMock(), feature=True)
        self.assertNotIn("cropHints", photo)
        hints = result["cropHints"]
        self.assertEqual(len(hints), 6)
        self.assertTrue(all(.1 <= v <= .9 for v in hints))
        self.assertEqual(result["focus"], hints[2:4])
        return hints

    def test_qinghui_garden_keeps_the_pool_below_the_waterfall(self):
        hints = self.ranked("0fd17496901f05e5428a68b144dc01f9711c39ba", 720,
                            (.5, .494, .511, .5, .511, .55))
        for ratio in (1.6, 2.08, 2.6):
            with self.subTest(ratio=ratio):
                _, top, _, bottom = visible(hints, 720, ratio)
                self.assertLess(top, 335)
                self.assertGreater(bottom, 679)

    def test_sensoji_keeps_the_roof_ridge_and_lantern(self):
        hints = self.ranked("0a7be2c91640b14aa68ad00f09ce7dc5a1169de4", 720,
                            (.45, .609, .493, .7, .493, .75))
        for ratio in (1.6, 2.08, 2.6):
            with self.subTest(ratio=ratio):
                _, top, _, bottom = visible(hints, 720, ratio)
                self.assertLess(top, 140)
                self.assertGreater(bottom, 445)

    def test_chaotian_palace_centres_the_hall_in_station_thumbnails(self):
        hints = self.ranked("795a59384e78e4e5a88186d47d1b653efcecb80b", 540,
                            (.1, .436, .5, .436, .491, .35))
        left, _, right, _ = visible(hints, 540, 1)
        self.assertAlmostEqual((left + right) / 2, 469, delta=12)
        self.assertLess(left, 220)
        self.assertGreater(right, 720)

    def test_skytree_keeps_the_spire_and_observation_decks(self):
        hints = self.ranked("9ba8a8b5d4920229eb5b1139f0ef4c7f23d2dc38", 638,
                            (.5, .67, .527, .75, .527, .9))
        for ratio in (1, 1.6, 2.08, 2.6):
            with self.subTest(ratio=ratio):
                _, top, _, bottom = visible(hints, 638, ratio)
                # At 2.6 the minimum allowed bias (.1) clips only the very tip.
                self.assertLess(top, 28 if ratio == 2.6 else 20)
                self.assertGreater(bottom, 270)

    def test_same_dimensions_do_not_inherit_some_other_originals_crop(self):
        self.assertEqual(self.ranked("1" * 40, 720), [.5, .5] * 3)
        self.assertEqual(self.ranked(None, 720), [.5, .5] * 3)
