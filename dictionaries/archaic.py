"""Generate Anji's offline Russian usage labels from the Russian Wiktionary dump."""
import argparse
import gzip
import hashlib
import json
import re
from pathlib import Path
from urllib.request import urlopen

ROOT = Path(__file__).resolve().parents[1]
VERSION = ROOT / 'dictionaries/wiktionary.txt'
OUTPUT = ROOT / 'app/src/main/resources/ru-archaic.txt.gz'
SOURCE = 'https://kaikki.org/ruwiktionary/'
WORD = re.compile(r'[а-яё]{2,48}')
# Labels belong to individual meanings. An example mentioning an old word is not a label.
OLD = re.compile(r'^(?:[а-яё-]+\.\s*,?\s*){0,6}устар\.(?!\s+или\b)(?:\s|,|$)')


def spelling(text):
    return text.lower().replace('\u0301', '').replace('\u0300', '')


def obsolete(sense):
    tags = sense.get('tags', [])
    return ('archaic' in tags or 'obsolete' in tags or 'устар.' in sense.get('raw_tags', [])
            or bool(OLD.match(next(iter(sense.get('glosses', [])), ''))))


def extract(entries):
    old, modern = set(), set()
    for entry in entries:
        if entry.get('lang_code') != 'ru':
            continue
        name = spelling(entry['word'])
        if not WORD.fullmatch(name):
            continue
        senses = entry.get('senses', [])
        # Unknown meanings and homonyms with a modern use protect their entire paradigm.
        archaic = entry['word'].islower() and bool(senses) and all(map(obsolete, senses))
        forms = old if archaic else modern
        forms.add(name)
        for row in entry.get('forms', []):
            value = spelling(row['form'])
            if archaic:
                if WORD.fullmatch(value):
                    old.add(value)
            else:
                # A modern table cell may list several spellings with stress and footnotes.
                modern.update(WORD.findall(value))
    protected = {word.replace('ё', 'е') for word in modern}
    return sorted(word for word in old if word.replace('ё', 'е') not in protected)


def entries(path):
    with gzip.open(path) as stream:
        for line in stream:
            if re.search(rb'"lang_code"\s*:\s*"ru"', line):
                yield json.loads(line)


def current_version():
    with urlopen(SOURCE + 'rawdata.html', timeout=30) as reply:
        page = reply.read().decode()
    return re.search(r'data extracted on (\d{4}-\d{2}-\d{2}) from the ruwiktionary dump', page)[1]


def download(path, version):
    if current_version() != version:
        raise ValueError('The Wiktionary snapshot moved. Refresh the Renovate proposal.')
    with urlopen(SOURCE + 'raw-wiktextract-data.jsonl.gz', timeout=120) as reply, path.open('wb') as out:
        while chunk := reply.read(1024 * 1024):
            out.write(chunk)
            if out.tell() > 800_000_000:
                raise ValueError('Unexpected Wiktionary dump size')
    if current_version() != version:
        raise ValueError('Wiktionary changed during download')


def validate(words):
    if not (30000 < len(words) < 250000 and words == sorted(set(words))
            and all(WORD.fullmatch(word) for word in words) and 'посему' in words
            and not set(words).intersection({'почему', 'ей', 'братья', 'град', 'стол', 'живот', 'ныне'})):
        raise ValueError('Check Russian forms, meanings and source format')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--download', action='store_true')
    parser.add_argument('--check', action='store_true')
    parser.add_argument('dump', type=Path, nargs='?')
    args = parser.parse_args()
    version = VERSION.read_text().strip()
    if not re.fullmatch(r'\d{4}-\d{2}-\d{2}', version):
        raise ValueError('Invalid extraction date')
    if args.check:
        with gzip.open(OUTPUT, 'rt', encoding='utf-8') as f:
            if not re.fullmatch(rf'{version} [a-f0-9]{{64}}\n', f.readline()):
                raise ValueError('Regenerate Russian usage labels for this Wiktionary version')
            validate(f.read().splitlines())
        return
    if not args.dump:
        parser.error('specify a local dump path')
    if args.download:
        download(args.dump, version)
    with args.dump.open('rb') as f:
        digest = hashlib.file_digest(f, 'sha256').hexdigest()
    words = extract(entries(args.dump))
    validate(words)
    data = '\n'.join([f'{version} {digest}', *words, '']).encode()
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_bytes(gzip.compress(data, mtime=0))
    print(version, digest, len(words), 'Russian spellings')


if __name__ == '__main__':
    main()
