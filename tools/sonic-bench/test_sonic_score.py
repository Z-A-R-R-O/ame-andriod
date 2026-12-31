import unittest

from sonic_score import compute_cer, compute_wer, normalize_text, score_results


class SonicScoreTest(unittest.TestCase):
    def test_unicode_normalization_preserves_tamil(self):
        self.assertEqual(normalize_text("வாட்ஸ்அப், திற!"), "வாட்ஸ்அப் திற")

    def test_exact_match_zero_error(self):
        self.assertEqual(compute_wer("Open WhatsApp!", "open whatsapp"), 0.0)
        self.assertEqual(compute_cer("WhatsApp open pannu", "whatsapp open pannu"), 0.0)

    def test_score_results_aggregates_by_language_and_tags(self):
        prompts = [
            {"id": "en-01", "lang": "en", "expected": "Open WhatsApp", "expected_intent": "OPEN_APP"},
            {"id": "ta-01", "lang": "ta", "expected": "வாட்ஸ்அப் திற", "expected_intent": "OPEN_APP"},
        ]
        results = [
            {"id": "en-01", "transcript": "Open WhatsApp", "observed_intent": "OPEN_APP", "tags": []},
            {"id": "ta-01", "transcript": "வாட்ஸ்அப்", "observed_intent": "UNCLEAR", "tags": ["CLIP_TAIL"]},
        ]
        s = score_results(prompts, results)
        self.assertEqual(s["n"], 2)
        self.assertEqual(s["intent_accuracy"], 0.5)
        self.assertEqual(s["clipped_count"], 1)
        self.assertIn("en", s["by_lang"])
        self.assertIn("ta", s["by_lang"])


if __name__ == "__main__":
    unittest.main()
