from argparse import Namespace
from pathlib import Path
from unittest import TestCase
from unittest.mock import patch
from qa_lab.core import Context
from qa_lab.suites import navigation

class NavDispatchTest(TestCase):
    def ctx(self,**opts):
        base=dict(case=None,quick=False)
        return Context(None,Namespace(**{**base,**opts}),Path('.'),Path('log'),Path('report'))
    def test_short_only_goes_to_primitives_with_correct_case_keys(self):
        ctx=self.ctx(case='N7,n7blocks')
        with patch('qa_lab.suites.primitives.run',return_value={'status':'FAIL'}) as run:
            r=navigation.run(ctx)
        self.assertEqual(run.call_args.args[0].options.case,'N7,N7BLOCKS')
        self.assertEqual(ctx.options.case,'N7,n7blocks')
        self.assertEqual((r['status'],r['total']),('FAIL',0))

    def test_auto_with_primitives_does_not_repeat_short(self):
        with patch.object(navigation,'ROUTES',()),patch('qa_lab.suites.primitives.run') as run:
            navigation.run(self.ctx(nav_long_only=True))
        run.assert_not_called()

    def test_navigation_alias_keeps_route_ids_and_append_order(self):
        with patch('qa_lab.suites.primitives.cases',
                   return_value=[(x,x) for x in navigation.SHORT_KEYS]):
            cases=dict(navigation.cases(self.ctx()))
        self.assertEqual(list(cases)[:16],[r.id for r in navigation.ROUTES])
        self.assertEqual(list(cases)[16:],list(navigation.SHORT_KEYS))
