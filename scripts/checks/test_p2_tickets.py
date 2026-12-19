"""验证 P2 任务文档检查能拒绝不一致的规划。"""

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_docs


class P2TicketsTest(unittest.TestCase):
    def setUp(self):
        self.docs = check_docs.read_documents()
        self.index = "docs/tasks/p2/README.md"
        self.card = ".scratch/p2/issues/02-first-connect.md"
        check_docs.ERRORS.clear()
        self.addCleanup(check_docs.ERRORS.clear)

    def verify(self, expected=None):
        check_docs.check_p2_tickets(self.docs)
        if expected:
            self.assertTrue(any(expected in error for error in check_docs.ERRORS),
                            check_docs.ERRORS)
        else:
            self.assertEqual([], check_docs.ERRORS)

    def test_current_documents(self):
        self.verify()

    def test_missing_card(self):
        del self.docs[self.card]
        self.verify("未登记或缺失")

    def test_duplicate_number(self):
        self.docs[self.index] = self.docs[self.index].replace("[P2-02]", "[P2-01]")
        self.verify("编号缺失、重复")

    def test_cycle(self):
        self.docs[self.index] = self.docs[self.index].replace("| 无 | 演示首次连接", "| 02 | 演示首次连接")
        self.verify("形成逆序依赖")

    def test_dependency_mismatch(self):
        self.docs[self.card] = self.docs[self.card].replace("**前置任务** P2-01", "**前置任务** 无")
        self.verify("依赖不一致")

    def test_unknown_acceptance(self):
        self.docs[self.index] = self.docs[self.index].replace(" | A01 |", " | A99 |")
        self.verify("不存在的规格验收编号")

    def test_acceptance_mismatch(self):
        self.docs[self.card] = self.docs[self.card].replace("A01。", "A02。")
        self.verify("验收编号不一致")
