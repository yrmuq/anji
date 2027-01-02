set -eu
python3 -B dictionaries/test_archaic.py
python3 -B dictionaries/archaic.py --check
if [ -f .trivyignore.yaml ]; then
    yq eval . .trivyignore.yaml >/dev/null
fi
python3 - <<'PY'
import ast, re, xml.etree.ElementTree as ET
from pathlib import Path
ast.parse(Path('.github/scripts/device.py').read_text())
if not Path('app').is_dir():
    assert Path('VERSION').read_text().strip() == '0.0.0'
    exit()
root=Path('app/src/main')
def strings(folder):
    resources = ET.parse(root/'res'/folder/'strings.xml').getroot()
    def placeholders(element):
        return sorted(re.findall(r'%\d+\$[ds]', ''.join(element.itertext())))
    formats = {('string', element.attrib['name']): placeholders(element)
               for element in resources.findall('string')}
    for plural in resources.findall('plurals'):
        forms = {item.attrib['quantity']: placeholders(item) for item in plural}
        required = {'one', 'other'} if folder == 'values' else {'one', 'few', 'many', 'other'}
        assert required <= forms.keys() and len(forms) == len(plural), plural.attrib
        assert all(args == forms['other'] for args in forms.values()), plural.attrib
        formats['plurals', plural.attrib['name']] = forms['other']
    return formats
assert strings('values') == strings('values-ru'), 'Translation or format mismatch'
codes=re.findall(r'ANJI-E\d+', (root/'java/com/yrmuq/anji/core/errors/AnjiError.kt').read_text())
catalog=re.findall(r'ANJI-E\d+', Path('docs/errors.md').read_text())
assert len(codes)==len(set(codes)) and sorted(codes)==sorted(catalog), 'Error catalog mismatch'
PY
