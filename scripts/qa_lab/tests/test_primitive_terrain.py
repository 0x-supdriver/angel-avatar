import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from qa_lab.core import MARKER
from qa_lab.suites.primitives import _terrain_mode

class Harness:
    def __init__(self):
        self.calls=[]
    def cmd(self,cmd):
        self.calls.append(cmd)
        return "已重新加载 angelavatar 配置文件并同步至在线假人。"

class TestOverride(unittest.TestCase):
    def test_restore_other_actor_and_original_bytes_even_after_assertion(self):
        with tempfile.TemporaryDirectory() as d:
            base=Path(d)
            cfg=base/'config/angelavatar/overrides.json'
            cfg.parent.mkdir(parents=True)
            (base/'.angelavatar-qa-lab').write_text(MARKER)
            ctx=SimpleNamespace(log=base/'logs/latest.log')
            original=b'{ "other": { "edgeAutoSneak": true }, "test": {"lowHealthRatio":0.6}}\n'
            cfg.write_bytes(original)
            h=Harness()
            with self.assertRaises(AssertionError):
                with _terrain_mode(ctx,h,'test',False):
                    fresh=json.loads(cfg.read_bytes())
                    self.assertTrue(fresh['other']['edgeAutoSneak'])
                    self.assertEqual(fresh['test'],{'lowHealthRatio':.6,'allowWorldModify':False})
                    raise AssertionError("fixture failed")
            self.assertEqual(cfg.read_bytes(),original)
            self.assertEqual(h.calls,["angela config reload","angela config reload"])

    def test_reject_config_outside_marked_lab(self):
        with tempfile.TemporaryDirectory() as d:
            ctx=SimpleNamespace(log=Path(d)/'logs/latest.log')
            h=Harness()
            with self.assertRaises(RuntimeError):
                with _terrain_mode(ctx,h,'test',True):
                    self.fail("unexpected edit")
            self.assertEqual(h.calls,[])
