import unittest

from archaic import extract


def entry(word, *meanings, forms=(), lang='ru'):
    return dict(word=word, lang_code=lang, senses=[dict(glosses=[s]) for s in meanings],
                forms=[dict(form=f) for f in forms])


class RussianUsageTest(unittest.TestCase):
    def test_require_every_meaning_to_be_archaic(self):
        entries = [
            entry('посему', 'устар. поэтому'),
            entry('владычество', 'книжн., устар. власть', forms=['влады́чества']),
            entry('живот', 'устар. жизнь', 'часть тела', forms=['живота́']),
            entry('слово', 'отсылка к устар. форме'),
            entry('иной', 'устар. или высок. другой'),
            entry('пример', 'устар. образец', lang='uk'),
        ]
        self.assertEqual(extract(entries), ['владычества', 'владычество', 'посему'])

    def test_protect_modern_forms_across_entries(self):
        entries = [
            entry('братья', 'устар. монахи'), entry('брат', 'родственник', forms=['бра́тья // бра́ты^△']),
            entry('ей', 'устар. действительно'), entry('она', 'местоимение', forms=['ей^△, ней^△']),
            entry('град', 'устар. город'), entry('град', 'осадки'),
            entry('летный', 'устар. старый'), entry('лётный', 'связанный с полётами'),
            entry('дар', 'устар. дань'), entry('дар'),
        ]
        self.assertEqual(extract(entries), [])
        self.assertEqual(extract(reversed(entries)), [])


if __name__ == '__main__':
    unittest.main()
