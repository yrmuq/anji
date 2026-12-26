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
ime = app + '/com.yrmuq.anji.ime.AnjiInputMethodService'
root = '/data/data/' + app
prefs = root + '/shared_prefs/anji_preferences.xml'


def shell(command):
    return sp.check_output(['adb', 'shell', command], text=True, timeout=40).strip()


def start():
    shell('am start -W -S -n ' + component)
    time.sleep(2)
    assert shell('pidof ' + app)


def screen():
    shell('uiautomator dump /sdcard/window.xml')
    return ET.fromstring(shell('cat /sdcard/window.xml'))


def tap(node):
    x, y, right, bottom = map(int, re.findall(r'\d+', node.get('bounds')))
    shell(f'input tap {(x+right)//2} {(y+bottom)//2}')
    time.sleep(1)


def capture(name):
    with open('screens/'+name+'.png', 'wb') as out:
        sp.run(['adb','exec-out','screencap','-p'], stdout=out, check=True)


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
    shell('ime set '+ime)
    shell('settings put secure show_ime_with_hard_keyboard 1')
    assert shell('settings get secure default_input_method') == ime
    for theme, mode in [('dark','yes'),('light','no')]:
        shell('cmd uimode night '+mode)
        start()
        capture('settings-'+theme)
        assert any(n.get('text')=='Appearance' for n in screen().iter())
        for _ in range(5):
            item=next((n for n in screen().iter() if n.get('text')=='My Dictionary'),None)
            if item is not None:
                break
            shell('input swipe 530 1700 530 720 380')
            time.sleep(1)
        assert item is not None
        tap(item)
        tree=screen()
        assert 'sunbeam' in ET.tostring(tree, encoding='unicode')
        tap(next(n for n in tree.iter() if n.get('class')=='android.widget.EditText'))
        time.sleep(2)
        assert 'mInputShown=true' in shell('dumpsys input_method')
        capture('screenshot-'+theme)
    shell('settings put system font_scale 1.3')
    shell('wm size 900x1800')
    shell('cmd locale set-app-locales '+app+' --user 0 --locales ru-RU')
    start()
    capture('russian-large')
    assert any(n.get('text')=='Оформление' for n in screen().iter())
    assert 'FATAL EXCEPTION' not in shell('logcat -b crash -d')


if __name__ == '__main__':
    {'seed': seed, 'test': exercise}[sys.argv[1]]()
