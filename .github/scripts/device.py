"""Exercise the installed, signed APK on an isolated, disposable emulator."""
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


def seed():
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
    sp.run(['adb','shell','cat > '+file], input=b'{"schemaVersion":1,"words":[{"word":"sunbeam","locale":"en","frequency":1,"addedAtMs":1}]}', check=True)
    shell(f'chown {uid}:{uid} {file} && restorecon {file}')


def exercise():
    assert ET.fromstring(shell('cat '+prefs)).find("int[@name='vibration_strength']").get('value') == '61'
    assert 'sunbeam' in shell('cat '+root+'/files/personal_dictionary.json')
    Path('screens').mkdir(exist_ok=True)
    shell('ime enable '+ime)
    shell('settings put secure show_ime_with_hard_keyboard 1')
    for theme, mode in [('dark','yes'),('light','no')]:
        shell('cmd uimode night '+mode)
        start()
        assert any(n.get('text')=='Appearance' for n in screen().iter())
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
        shell('ime enable '+ime)
        shell('ime set '+ime)
        time.sleep(2)
        tap(next(n for n in tree.iter() if n.get('class')=='android.widget.EditText'))
        time.sleep(2)
        state=shell("dumpsys input_method | grep -E 'mCurId=|mInputShown=|mIsInputViewShown=|mSelectedMethodId=' || true")
        print('Input method:',state,flush=True)
        assert shell('settings get secure default_input_method') == ime
        assert 'mInputShown=true' in state or 'mIsInputViewShown=true' in state
        capture('screenshot-'+theme)
        shell('input keyevent BACK')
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
    assert 'Process: '+app+', PID:' not in shell('logcat -b crash -d')


if __name__ == '__main__':
    try:
        {'seed': seed, 'test': exercise}[sys.argv[1]]()
    except Exception:
        Path('screens').mkdir(exist_ok=True)
        capture('failed')
        raise
