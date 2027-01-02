"""Exercise the installed, signed APK on an isolated, disposable emulator."""
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET

app = os.environ['APP_ID']
component = app + '/com.yrmuq.anji.ui.SettingsActivity'
ime = app + '/' + ('com.yrmuq.anji' if app.endswith('.dev') else '') + '.ime.AnjiInputMethodService'
root = '/data/data/' + app
prefs = root + '/shared_prefs/anji_preferences.xml'


def device(*args):
    for attempt in range(3):
        result=sp.run(['adb',*args],capture_output=True,timeout=45)
        if not result.returncode:
            return result.stdout
        print(result.stderr.decode(),flush=True)
        if attempt==2 or b'offline' not in result.stderr:
            result.check_returncode()
        sp.run(['adb','reconnect','offline'],timeout=10)
        sp.run(['adb','wait-for-device'],check=True,timeout=45)
        time.sleep(2)


def shell(command):
    return device('shell',command).decode().strip()


def start():
    shell('am start -W -S -n ' + component)
    time.sleep(2)
    assert shell('pidof ' + app)


def screen():
    for _ in range(4):
        shell('uiautomator dump /sdcard/window.xml')
        tree=ET.fromstring(shell('cat /sdcard/window.xml'))
        labels=[n.get('text','') for n in tree.iter() if n.get('text')]
        print('Screen:', labels[:24], flush=True)
        if not any('Pixel Launcher' in text and 'responding' in text for text in labels):
            return tree
        shell('ime enable '+ime)
        shell('ime set '+ime)
        time.sleep(2)
        tap(next(n for n in tree.iter() if n.get('text')=='Close app'))
        time.sleep(2)
    raise RuntimeError('Pixel Launcher is blocking the device')


def tap(node):
    x, y, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
    shell(f'input tap {(x+right)//2} {(y+bottom)//2}')
    time.sleep(1)


def capture(name):
    image=device('exec-out','screencap','-p')
    assert image.startswith(b'\x89PNG')
    Path('screens/'+name+'.png').write_bytes(image)


def seed_files(root, prefs):
    # Keep Android's original file ownership and labels.
    assert shell('id -u') == '0'
    data = ET.fromstring(shell('cat '+prefs))
    for node in list(data):
        if node.get('name') == 'vibration_strength':
            data.remove(node)
    ET.SubElement(data, 'int', name='vibration_strength', value='61')
    sp.run(['adb','shell','cat > '+prefs], input=ET.tostring(data), check=True)
    file = root + '/files/personal_dictionary.json'
    uid = shell('stat -c %u '+root)
    assert uid.isdigit()
    shell(f'mkdir -p {root}/files && chown {uid}:{uid} {root}/files && restorecon {root}/files')
    sp.run(['adb','shell','cat > '+file], input=b'{"schemaVersion":1,"words":[{"word":"sunbeam","locale":"en","frequency":1,"addedAtMs":1}]}', check=True)
    shell(f'chown {uid}:{uid} {file} && restorecon {file}')


def label(tree, text):
    return next((n for n in tree.iter() if n.get('text', '').casefold() == text.casefold()), None)


def scroll_to(text):
    for _ in range(7):
        item = label(screen(), text)
        if item is not None:
            _, top, _, bottom = map(int, re.findall(r'\d+', item.get('bounds')))
            if bottom - top > 60:
                return item
        shell('input swipe 450 1400 450 550 350')
        time.sleep(0.5)
    raise AssertionError('Missing ' + text)


def typed():
    return next(n.get('text', '').casefold() for n in screen().iter()
                if n.get('class') == 'android.widget.EditText')


def capture_keyboard_strip(theme):
    # Tap a nonsense word on the Pixel 6 keyboard, then capture the count before release.
    shell('input tap 350 1745; input tap 732 1745; input tap 350 1745; input tap 732 1745')
    time.sleep(0.1)
    if theme == 'light':
        capture('save-typing')
    time.sleep(0.9)
    capture('save-word-' + theme)
    assert typed() == 'кшкш', 'Unexpected keyboard input'
    with sp.Popen(['adb', 'shell', 'input swipe 1000 2050 100 2050 1600']) as swipe:
        time.sleep(0.9)
        capture('delete-count-' + theme)
        assert swipe.wait(timeout=10) == 0
    assert typed() in ('', 'search'), 'Swipe left did not delete the whole selection'
    if theme == 'light':
        capture_save_scenarios()
    else:
        shell('input keyevent BACK')
        shell('wm user-rotation lock 1')
        time.sleep(2)
        tap(next(n for n in screen().iter() if n.get('class') == 'android.widget.EditText'))
        time.sleep(1)
        state = shell('dumpsys input_method')
        assert 'mInputShown=true' in state or 'mIsInputViewShown=true' in state
        capture('landscape')
        shell('wm user-rotation lock 0')
        time.sleep(2)


def capture_save_scenarios():
    # Use the actual keyboard so Android sends the same cursor updates as during typing.
    def type_keys(keys, name, pause=0.2):
        shell('; '.join(f'input tap {x} {y}' for x, y in keys))
        time.sleep(pause)
        capture('save-' + name)

    space, backspace = (530, 2180), (1000, 2050)
    k, sh = (350, 1745), (732, 1745)
    type_keys([k, sh, k, sh, space], 'space')
    type_keys([backspace, (855, 2180), space], 'punctuation')
    type_keys([k, backspace], 'deleting', 0.1)
    time.sleep(0.6)
    capture('save-after-deletion')
    # Type "првиет", commit "привет", then remove the separator and undo.
    typo = [(445, 1890), (540, 1890), (250, 1890), (540, 2040), (445, 1745), (627, 2040)]
    type_keys(typo + [space], 'corrected')
    assert typed().endswith('. привет '), 'Autocorrection or its trailing space was lost'
    type_keys([backspace, backspace], 'undo')
    assert typed().endswith('. првиет'), 'Backspace did not restore the typed spelling'

    # Switching to ?123 must preserve the misspelling until the closing bracket is tapped.
    typo = [(540, 1890), (636, 1890), (540, 1890), (452, 2040), (348, 1890),
            (732, 1890), (716, 2040), (540, 1745), (636, 1890)]
    switch_layout, bracket = (90, 2180), (910, 1890)
    shell('; '.join(f'input tap {x} {y}' for x, y in [space, *typo, switch_layout]))
    assert typed().endswith(' рормально'), 'The symbol layer changed the pending word'
    shell(f'input tap {bracket[0]} {bracket[1]}')
    assert typed().endswith(' нормально)'), 'The closing bracket did not commit the correction'
    # Check that the signed APK contains the offline labels and uses them on Space.
    archaic = [(445, 1890), (636, 1890), (365, 2040), (445, 1745), (452, 2040), (255, 1745)]
    shell('; '.join(f'input tap {x} {y}' for x, y in [switch_layout, space, *archaic, space]))
    assert typed().endswith(' почему '), 'Expected посему to become почему'
    type_keys([(168, 405)], 'inside-word')


def exercise_data(theme):
    ru = theme == 'russian-large'
    start()
    button = scroll_to('Экспорт' if ru else 'Export')
    if ru:
        # The large-font dev version wraps and can leave the badge below the first swipe.
        statuses = ('Последняя версия', 'Доступно обновление', 'Обновления не проверены')
        for _ in range(3):
            shell('input swipe 450 1400 450 550 350')
            time.sleep(0.5)
            tree = screen()
            badge = next((n for n in tree.iter() if n.get('content-desc') in statuses), None)
            if badge is None:
                continue
            left, top, right, bottom = map(int, re.findall(r'\d+', badge.get('bounds')))
            if right - left == bottom - top > 0:
                break
        else:
            raise AssertionError('Missing or clipped version badge')
        button = label(tree, 'Экспорт')
        assert button is not None
        presets = label(tree, 'Промт пресеты')
        assert presets is not None
        network = [n for n in tree.iter() if n.get('content-desc') == 'Локальная сеть']
        if int(shell('getprop ro.build.version.sdk')) >= 37:
            toggle, = network
            assert toggle.get('class') == 'android.widget.Switch' and toggle.get('checkable') == 'true'
            assert int(re.findall(r'\d+', presets.get('bounds'))[3]) <= int(re.findall(r'\d+', toggle.get('bounds'))[1])
        else:
            assert not network
    capture('data-' + theme)
    tap(button)
    tree = screen()
    assert label(tree, 'Экспорт данных' if ru else 'Export data') is not None
    capture('export-' + theme)
    if theme != 'light':
        shell('input keyevent BACK')
        return
    assert any('DeepSeek' in n.get('text', '') for n in tree.iter())
    assert label(tree, 'Learned word pairs').get('checked') == 'false'
    tap(label(tree, 'Select all'))
    tree = screen()
    assert label(tree, 'Learned word pairs').get('checked') == 'true'
    tap(label(tree, 'Select all'))
    tree = screen()
    assert label(tree, 'Export').get('enabled') == 'false'
    tap(label(tree, 'Personal dictionary'))
    tree = screen()
    assert not any('DeepSeek' in n.get('text', '') for n in tree.iter())
    tap(label(tree, 'Export'))
    tap(label(screen(), 'Save'))
    time.sleep(1)
    path = '/sdcard/Download/anji-backup.json'
    backup = json.loads(shell('cat ' + path))
    assert set(backup['sections']) == {'dictionary'}
    assert not backup['sections']['dictionary']['bigrams']
    words = backup['sections']['dictionary']['words']
    assert [w['word'] for w in words] == ['sunbeam']
    words[0]['word'] = 'moonlight'
    sp.run(['adb', 'shell', 'cat > ' + path], input=json.dumps(backup).encode(), check=True)
    tap(scroll_to('Import'))
    tree = screen()
    if label(tree, 'anji-backup.json') is None:
        roots = next((node for node in tree.iter() if node.get('content-desc') in ('Show roots', 'Open navigation drawer')), None)
        if roots is not None:
            tap(roots)
        else:
            shell('input swipe 1 800 750 800 350')
        drawer = screen()
        downloads = label(drawer, 'Downloads')
        if downloads is not None:
            tap(downloads)
        tree = screen()
    tap(label(tree, 'anji-backup.json'))
    tree = screen()
    capture('import-' + theme)
    assert label(tree, 'Personal dictionary') is not None and label(tree, 'Plugin settings') is None
    tap(label(tree, 'Import'))
    start()
    saved = json.loads(shell('cat ' + root + '/files/personal_dictionary.json'))
    assert [w['word'] for w in saved['words']] == ['moonlight']
    # Stop between replacing the dictionary and committing the rest of the import.
    shell('am force-stop ' + app)
    journal = root + '/files/restore.pending'
    uid = shell('stat -c %u ' + root)
    assert uid.isdigit()
    backup['sections']['wordHistory'] = {}
    sp.run(['adb', 'shell', 'cat > ' + journal], input=json.dumps(backup).encode(), check=True)
    shell(f'chown {uid}:{uid} {journal} && restorecon {journal}')
    sp.run(['adb', 'shell', 'cat > ' + root + '/files/personal_dictionary.json'],
           input=b'{"schemaVersion":1,"words":[]}', check=True)
    start()
    assert shell('if [ -e ' + journal + ' ]; then echo pending; fi') == ''
    saved = json.loads(shell('cat ' + root + '/files/personal_dictionary.json'))
    assert [w['word'] for w in saved['words']] == ['moonlight']
    print('Interrupted restore recovered the original dictionary', flush=True)
    # Simulate termination after replacing a file without parsing its original contents.
    shell('am force-stop ' + app)
    dictionary = root + '/files/personal_dictionary.json'
    rollback = {'transaction': 1, 'files': {'personal_dictionary.json': True},
                'settings': {'vibration_strength': 61}}
    sp.run(['adb', 'shell', 'cat > ' + journal], input=json.dumps(rollback).encode(), check=True)
    shell(f'chown {uid}:{uid} {journal} && restorecon {journal} && mv {dictionary} {dictionary}.previous')
    shell(f'echo damaged > {dictionary} && chown {uid}:{uid} {dictionary} && restorecon {dictionary}')
    start()
    assert shell('if [ -e ' + journal + ' ] || [ -e ' + dictionary + '.previous ]; then echo pending; fi') == ''
    assert json.loads(shell('cat ' + dictionary)) == saved
    assert ET.fromstring(shell('cat '+prefs)).find("int[@name='vibration_strength']").get('value') == '61'


def check_isolation():
    # Only the disposable Actions emulator may run the uninstall test.
    if (os.environ.get('GITHUB_ACTIONS') != 'true' or app != 'com.yrmuq.anji.dev'
            or '1' not in (shell('getprop ro.kernel.qemu'), shell('getprop ro.boot.qemu'))):
        raise RuntimeError('Isolation checks require the disposable Actions emulator')
    stable = app.removesuffix('.dev')
    # Shared Android checks install the verified stable APK before running Anji's tests.
    release = Path('coexist.apk')
    apk, = Path('dist').glob('*.apk')
    tools = Path(os.environ['ANDROID_HOME']) / 'build-tools' / '36.1.0'
    if not (tools/'apksigner').is_file():
        sp.run(['sdkmanager', 'build-tools;36.1.0'], check=True, timeout=180)
    signature = sp.check_output([tools/'apksigner', 'verify', '--print-certs', release], text=True)
    cert = sp.check_output(['yq', '-r', '.android.release.certificate', '.github/project.yml'], text=True).strip()
    assert 'Signer #1 certificate SHA-256 digest: ' + cert in signature.splitlines()
    for file, package, name in [(release, stable, 'Anji'), (apk, app, 'Anji dev')]:
        info = sp.check_output([tools/'aapt', 'dump', 'badging', file], text=True)
        assert f"package: name='{package}'" in info
        for suffix in ('', '-ru'):
            assert f"application-label{suffix}:'{name}'" in info.splitlines()
    stable_activity = stable + '/.ui.SettingsActivity'
    shell('am start -W -S -n ' + stable_activity)
    time.sleep(2)
    assert shell('pidof ' + stable)
    shell('am force-stop ' + stable)
    stable_root = '/data/data/' + stable
    stable_prefs = stable_root + '/shared_prefs/anji_preferences.xml'
    stable_dict = stable_root + '/files/personal_dictionary.json'
    seed_files(stable_root, stable_prefs)
    before = shell('sha256sum ' + stable_prefs + ' ' + stable_dict)
    assert 'moonlight' in shell('cat ' + root + '/files/personal_dictionary.json')
    assert shell('stat -c %u ' + root) != shell('stat -c %u ' + stable_root)
    device('uninstall', app)
    assert 'package:' + app not in shell('pm list packages ' + app).splitlines()
    assert shell('sha256sum ' + stable_prefs + ' ' + stable_dict) == before
    # Leave Dev installed for the shared removal and stable-marker check.
    device('install', 'previous.apk')
    start()
    shell('am force-stop ' + app)
    seed_files(root, prefs)
    device('install', '-r', str(apk))
    start()
    assert 'sunbeam' in shell('cat ' + root + '/files/personal_dictionary.json')
    assert shell('sha256sum ' + stable_prefs + ' ' + stable_dict) == before
    shell('am start -W -S -n ' + stable_activity)
    time.sleep(2)
    assert shell('pidof ' + stable)
    assert 'sunbeam' in shell('cat ' + stable_dict)
    print('Anji dev install, launch, upgrade and removal preserved Anji data', flush=True)


def exercise():
    assert ET.fromstring(shell('cat '+prefs)).find("int[@name='vibration_strength']").get('value') == '61'
    assert 'sunbeam' in shell('cat '+root+'/files/personal_dictionary.json')
    Path('screens').mkdir(exist_ok=True)
    shell('ime enable '+ime)
    shell('settings put secure show_ime_with_hard_keyboard 1')
    for theme, mode in [('dark','yes'),('light','no')]:
        shell('cmd uimode night '+mode)
        start()
        tree = screen()
        assert label(tree, 'Appearance') is not None
        switch = next(n for n in tree.iter() if n.get('class') == 'android.widget.Switch'
                      and n.get('content-desc') == 'Material You')
        assert switch.get('checkable') == switch.get('checked') == 'true'
        capture('settings-'+theme)
        for _ in range(5):
            item=next((n for n in screen().iter() if n.get('text')=='My Dictionary'),None)
            if item is not None and int(re.findall(r'\d+', item.get('bounds'))[3])-int(re.findall(r'\d+', item.get('bounds'))[1]) > 60:
                break
            shell('input swipe 530 1700 530 720 380')
            time.sleep(1)
        assert item is not None
        tap(item)
        tree=screen()
        assert 'sunbeam' in ET.tostring(tree, encoding='unicode')
        assert label(tree, 'Export') is None and label(tree, 'Import') is None
        shell('ime enable '+ime)
        shell('ime set '+ime)
        time.sleep(2)
        tap(next(n for n in tree.iter() if n.get('class')=='android.widget.EditText'))
        time.sleep(2)
        state=shell("dumpsys input_method | grep -E 'mCurId=|mInputShown=|mIsInputViewShown=|mSelectedMethodId=' || true")
        print('Input method:',state,flush=True)
        assert shell('settings get secure default_input_method') == ime
        assert 'mInputShown=true' in state or 'mIsInputViewShown=true' in state
        # The system may choose its English subtype when enabling the IME.
        if ET.fromstring(shell('cat '+prefs)).findtext("string[@name='active_locale']", 'ru') == 'en':
            shell('input tap 329 2180')
            time.sleep(2)
            assert ET.fromstring(shell('cat '+prefs)).findtext("string[@name='active_locale']") == 'ru'
        capture('screenshot-'+theme)
        capture_keyboard_strip(theme)
        shell('input keyevent BACK')
        exercise_data(theme)
    shell('settings put system font_scale 1.3')
    shell('wm size 900x1800')
    time.sleep(2)
    shell('am force-stop '+app)
    data = ET.fromstring(shell('cat '+prefs))
    for node in list(data):
        if node.get('name') == 'app_language':
            data.remove(node)
    ET.SubElement(data, 'string', name='app_language').text='RU'
    sp.run(['adb','shell','cat > '+prefs], input=ET.tostring(data), check=True)
    shell('cmd locale set-app-locales '+app+' --user 0 --locales ru-RU')
    start()
    capture('russian-large')
    assert any(n.get('text')=='Оформление' for n in screen().iter())
    exercise_data('russian-large')
    if app.endswith('.dev') and os.environ.get('MODE') == 'dev':
        check_isolation()
    assert 'Process: '+app+', PID:' not in shell('logcat -b crash -d')


if __name__ == '__main__':
    try:
        {'seed': lambda: seed_files(root, prefs), 'test': exercise}[sys.argv[1]]()
    except Exception:
        Path('screens').mkdir(exist_ok=True)
        capture('failed')
        raise
