import unittest
from unittest.mock import patch

import run_a12_benchmark as bench


class AcceptanceTests(unittest.TestCase):
    def test_rejects_latency_errors_wrong_answers_and_fabricated_citations(self):
        self.assertTrue(bench.qa_passes([5000] * 6, 6, 6, True))
        self.assertFalse(bench.qa_passes([5001] * 6, 6, 6, True))
        self.assertFalse(bench.qa_passes([1] * 5, 6, 6, True))
        self.assertFalse(bench.qa_passes([1] * 6, 6, 5, True))
        self.assertFalse(bench.qa_passes([1] * 6, 6, 6, False))

    def test_no_false_release_on_mock_or_failed_metric(self):
        qa = {"passed": True, "liveLlmAccuracyVerified": False}
        report = {"environment": {"nonMockAdapter": False}, "metrics": {"qaLatencyAndAccuracy": qa}}
        self.assertTrue(bench.accepted(report, True))
        self.assertFalse(bench.accepted(report, False))
        report["environment"]["nonMockAdapter"] = True
        self.assertFalse(bench.accepted(report, True))
        qa.update(liveLlmAccuracyVerified=True, passed=False)
        self.assertFalse(bench.accepted(report, False))

    def test_body_text_does_not_count_as_recognition(self):
        chunks = [{"sectionTitle": "课名", "content": "命中词"}, {"sectionTitle": "干扰项"}]
        self.assertEqual({"干扰项"}, bench.recognized_titles(chunks, "课名"))

    @patch.object(bench, "http_json")
    def test_async_failure_and_timeout_are_not_success(self, http):
        http.return_value = (200, {"code": 0, "data": {"status": "FAILED"}}, 1)
        with self.assertRaises(RuntimeError):
            bench.wait_task("http://localhost", "id", {})
        with self.assertRaises(TimeoutError):
            bench.wait_task("http://localhost", "id", {}, timeout=0)
