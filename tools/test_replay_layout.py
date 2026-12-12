import unittest

from replay_layout import paginate
from replay_storyboard import step_pages


class FixedFont:
    getlength = staticmethod(len)


class ReplayPaginationTest(unittest.TestCase):
    def check_layout(self, text, width, height):
        pages = paginate(text, FixedFont(), width, height)
        self.assertEqual("".join(p.text for p in pages), text.replace("\r\n", "\n"))
        for page in pages:
            self.assertLessEqual(len(page.lines), height)
            self.assertTrue(all(len(line) <= width for line in page.lines))
            self.assertEqual("".join(page.lines), page.text.replace("\n", ""))
        return [page.text for page in pages]

    def test_carry_whole_sentence_to_next_page(self):
        first = "先记录每颗恒星的位置。"
        second = "根据视差计算距离，再核对结果。"
        self.assertEqual((first + second).index("离"), 18)
        self.assertEqual(self.check_layout(first + second, 9, 2), [first, second])

    def test_long_sentence_breaks_at_clause_then_word(self):
        self.assertEqual(self.check_layout("记录位置，测算天体距离；重复观测，再校验结果。", 7, 2),
                         ["记录位置，测算天体距离；", "重复观测，再校验结果。"])
        pages = self.check_layout("观测天体距离" * 8, 5, 2)
        for before, after in zip(pages, pages[1:]):
            self.assertFalse(before.endswith("距") and after.startswith("离"))

    def test_quotes_numbers_and_non_bmp_graphemes(self):
        self.assertEqual(self.check_layout("初测“距离可靠吗？”复测“旁边那颗呢？”记录完毕。", 7, 2),
                         ["初测“距离可靠吗？”", "复测“旁边那颗呢？”", "记录完毕。"])
        for token in ("123.45", "HD-12345", "1,234.56", "12:34:56"):
            pages = self.check_layout("先记录数据 " + token + " 再计算距离。", 6, 2)
            self.assertTrue(any(token in p for p in pages))
        text = "🔭观测。\r\n\n距离。👩🏽‍🚀再读。"
        self.assertTrue(any("👩🏽‍🚀" in p for p in self.check_layout(text, 8, 2)))
        identifier = "A" * 70 + "e\u0301" + "B" * 17
        self.assertTrue(any("e\u0301" in p for p in self.check_layout(identifier, 7, 2)))

    def test_narration_uses_source_paragraph_breaks_not_visual_line_breaks(self):
        text = "HIP 12345\n方位角 147.99°，高度角 20.21°。"
        pages = step_pages({"text": text}, 4, 1, "note", None, {})
        self.assertEqual(len(pages), 1)
        self.assertEqual(pages[0].speech, "第4步，笔记。笔记内容。" + text)
