import argparse
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from qa_lab import __main__ as cli
from qa_lab.core import Context, checked_server

PREFIX="[16Dec2026 11:20:30.032] [Server thread/INFO] [net.minecraft.server.MinecraftServer/]: "
class RunnerTest(unittest.TestCase):
    def test_chat_operator_exact_commands(self):
        for value in ('1','2','#503'):
            self.assertEqual(cli._chat_command(PREFIX + '<QATester> ' + value, 'qatester'), value)
        self.assertEqual(cli._chat_command(PREFIX + '[Not Secure] <QATester> #101', 'QATester'), '#101')

    def test_chat_rejects_other_author_or_system_text(self):
        for value in ('<SomebodyElse> 1','[Server] <QATester> 1','[DEBUG][QATester] 1',
                      '<QATester> hi 1','<QATester> #9','<QATester> 1 hi'):
            self.assertIsNone(cli._chat_command(PREFIX + value, 'QATester'), value)

    def test_chat_rejects_rcon_or_wrong_logger(self):
        self.assertIsNone(cli._chat_command(PREFIX.replace('Server thread','RCON Client #1') + '<QATester> 1', 'QATester'))
        self.assertIsNone(cli._chat_command(PREFIX.replace('MinecraftServer/', 'OtherLogger') + '<QATester> 1', 'QATester'))

    def test_order_and_numbering(self):
        class Module:
            @staticmethod
            def cases(ctx):
                return [('a','First'),('b','Second')]
        with patch.object(cli,'_module',return_value=Module()):
            items=cli.items(None,['primitives','navigation'])
        self.assertEqual([m.number for m in items],[101,102,501,502])

    def test_refuses_unmarked_server(self):
        with tempfile.TemporaryDirectory() as folder:
            with self.assertRaises(SystemExit):
                checked_server(Path(folder))

    def test_candidate_case_is_not_written_back(self):
        with tempfile.TemporaryDirectory() as folder:
            path=Path(folder)
            ctx=Context(None,argparse.Namespace(case=None),path,path/'log',path/'out.jsonl')
            class Module:
                @staticmethod
                def run(local):
                    return {'status':'PASS','case_seen':local.options.case}
            with patch.object(cli,'_module',return_value=Module()):
                row=cli._one(ctx,'pvp','one',301)
            self.assertEqual(row['case_seen'],'one')
            self.assertEqual(row['number'],301)
            self.assertIsNone(ctx.options.case)

if __name__=='__main__':
    unittest.main()
