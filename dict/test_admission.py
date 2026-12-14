"""验证词库发布的来源追踪、未审核隔离及双向冲突保护。"""
import json
import tempfile
import unittest
from pathlib import Path
from admission import admit


class AdmissionTest(unittest.TestCase):
    def test_unreviewed_pair_is_deferred_even_when_source_sounds_authoritative(self):
        with tempfile.TemporaryDirectory() as folder:
            approval = Path(folder) / "approved.json"
            approval.write_text(json.dumps({"布署": "部署"}), encoding="utf-8")
            accepted, deferred = admit({"布署": "部署", "极大": "吉他"},
                                       {"极大": ["sighan", "xxqg"]}, approval)
            self.assertEqual({"布署": "部署"}, accepted)
            self.assertEqual(["sighan", "xxqg"], deferred[0]["sources"])

    def test_missing_registry_and_cycles_block_publication(self):
        with tempfile.TemporaryDirectory() as folder:
            approval = Path(folder) / "approved.json"
            with self.assertRaises(ValueError):
                admit({}, {}, approval)
            approval.write_text(json.dumps({"甲词": "乙词", "乙词": "甲词"}), encoding="utf-8")
            with self.assertRaises(ValueError):
                admit({"甲词": "乙词", "乙词": "甲词"}, {}, approval)


if __name__ == "__main__":
    unittest.main()
