set -eu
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
    return {element.attrib['name']:re.findall(r'%\d+\$[ds]',element.text or '') for element in
            ET.parse(root/'res'/folder/'strings.xml').getroot().findall('string')}
assert strings('values') == strings('values-ru'), 'Translation or format mismatch'
codes=re.findall(r'ANJI-E\d+', (root/'java/com/yrmuq/anji/core/errors/AnjiError.kt').read_text())
catalog=re.findall(r'ANJI-E\d+', Path('docs/errors.md').read_text())
assert len(codes)==len(set(codes)) and sorted(codes)==sorted(catalog), 'Error catalog mismatch'
PY
