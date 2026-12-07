#!/usr/bin/env python3
"""Opt-in physical GarageAid recovery test; restores this app's camera rights in finally.
Does not alter other packages or read/write authentication secrets.
"""
import argparse
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET

parser = argparse.ArgumentParser()
parser.add_argument('--adb', default='adb')
parser.add_argument('--serial', required=True)
args = parser.parse_args()
adb = [args.adb, '-s', args.serial]
package = 'com.bluegrain.garageaid'
activity = package + '/.MainActivity'
results = {}

def call(*items, timeout=15):
    return subprocess.check_output(adb + list(items), timeout=timeout, text=True).strip()

def shell(*items):
    return call('shell', *items)

def wait(check, timeout=25):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if check():
            return
        time.sleep(0.2)
    raise AssertionError('Timed out waiting for device recovery state')

def foreground():
    return 'isForeground=true' in shell('dumpsys', 'activity', 'services', package)

def window():
    shell('uiautomator', 'dump', '/sdcard/garageaid-recovery-window.xml')
    return ET.fromstring(shell('cat', '/sdcard/garageaid-recovery-window.xml'))

def text():
    return '\n'.join(n.get('text', '') for n in window().iter('node'))

def tap_node(node):
    x1, y1, x2, y2 = map(int, re.findall(r'\d+', node.get('bounds')))
    shell('input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))

def preferences():
    # Parse in memory; do not print the token or the raw XML.
    tree = ET.fromstring(call('exec-out', 'run-as', package, 'cat', 'shared_prefs/garageaid.xml'))
    return {n.get('name'): n.text or n.get('value') for n in tree if n.get('name') in {'source', 'wanted'}}

initial = preferences()
assert initial.get('source', '').startswith('camera:'), 'Choose a camera before this opt-in test'
assert initial.get('wanted') == 'true', 'Start GarageAid before this opt-in test'
ops = shell('cmd', 'appops', 'get', package, 'CAMERA')
uid_match = re.search(r'Uid mode: CAMERA: (\w+)', ops)
uid_mode = uid_match.group(1) if uid_match else 'default'
try:
    shell('am', 'start', '-n', activity)
    wait(foreground)
    wait(lambda: 'Скажите:' in text())
    print('Testing camera loss by denying this app camera access', flush=True)
    shell('cmd', 'appops', 'set', '--uid', package, 'CAMERA', 'ignore')
    wait(lambda: not foreground())
    message = text()
    assert 'Камера' in message or 'камер' in message.lower(), message
    assert preferences() == initial
    results['camera_access_loss'] = 'Russian recovery message; service released; source retained'
    shell('cmd', 'appops', 'set', '--uid', package, 'CAMERA', uid_mode)
    resume = next(n for n in window().iter('node') if n.get('text') == 'Продолжить')
    tap_node(resume)
    wait(foreground)
    wait(lambda: 'Скажите:' in text())
    results['camera_access_resume'] = 'Selected camera resumes without another source choice'
    print('Testing revoked Android camera permission', flush=True)
    shell('pm', 'revoke', package, 'android.permission.CAMERA')
    wait(lambda: not foreground())
    assert preferences() == initial
    shell('am', 'start', '-n', activity)
    popup = window()
    deny = next(n for n in popup.iter('node') if n.get('resource-id', '').endswith('/permission_deny_button'))
    tap_node(deny)
    wait(lambda: 'Разрешите микрофон' in text())
    assert not foreground()
    assert preferences() == initial
    results['permission_revocation'] = 'Russian permission instructions; selected source survives process death'
finally:
    shell('cmd', 'appops', 'set', '--uid', package, 'CAMERA', uid_mode)
    shell('pm', 'grant', package, 'android.permission.CAMERA')
    shell('am', 'force-stop', package)
    shell('am', 'start', '-n', activity)
    wait(foreground)
    wait(lambda: 'Скажите:' in text())
    results['restored'] = preferences() == initial
print(json.dumps(results, ensure_ascii=False, indent=2))
