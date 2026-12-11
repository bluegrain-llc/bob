#!/usr/bin/env python3
"""Index native widget definitions for demand-driven UI discovery; fail on stale coverage."""
import argparse
from dataclasses import dataclass
import hashlib
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parent.parent
SOURCE = Path('android/app/src/main/java/com/bluegrain/garageaid')
ASSET = Path('android/app/src/main/assets/ui-catalog.json')
# Classify screens once; widgets themselves are discovered from source, never hand-listed.
PAGES = {
    'TaskAction.kt': '/shared', 'DeviceAccessUi.kt': '/shared',
    'AppStorageUi.kt': '/settings/app-storage',
    'AssistantNameInput.kt': '/settings/helper-name', 'CameraRecovery.kt': '/settings/recover-camera',
    'CarFilesScreen.kt': '/cars', 'CarKnowledgeUi.kt': '/cars', 'DiagnosticsWorkspace.kt': '/diagnostics',
    'DialogNavigation.kt': '/shared', 'GarageAidUi.kt': '/shared', 'PhoneRoot.kt': '/shared', 'TabletRoot.kt': '/shared',
    'ObdDataView.kt': '/diagnostics', 'ObdDongleSetup.kt': '/diagnostics/adapter',
    'ObdEvidence.kt': '/diagnostics/saved-readings', 'ObdMetricsWorkspace.kt': '/diagnostics/metrics',
    'ObdGraphHelp.kt': '/diagnostics/metrics',
    'SavedReadingsWorkspace.kt': '/diagnostics/saved-readings', 'SavedCaptureTransfer.kt': '/diagnostics/saved-readings',
    'ObdObservations.kt': '/diagnostics/saved-readings', 'ObdReports.kt': '/diagnostics/saved-readings',
    'WorkshopAdapters.kt': '/diagnostics/adapter/registered', 'ObdSettings.kt': '/diagnostics/adapter', 'ObdSetupHelp.kt': '/diagnostics/adapter',
    'RecoveryUi.kt': '/shared', 'SettingsUi.kt': '/settings', 'SetupGuide.kt': '/setup', 'UiFilesystem.kt': None,
    'VehiclesScreen.kt': '/cars', 'VinEntryScreen.kt': '/cars', 'VoiceCheck.kt': '/settings/check-voice',
    'WorkbenchUi.kt': '/worklog', 'MediaCaptureUi.kt': '/capture', 'PhoneActivityUi.kt': '/shared',
}
TYPES = {
    'TaskAction': 'button', 'DeviceAccessRow': 'button', 'PermissionAccessRow': 'button', 'CameraAccessRow': 'button', 'BluetoothAccessRow': 'button',
    'Text': 'text', 'BasicText': 'text', 'OutlinedTextField': 'field', 'TextField': 'field',
    'BasicTextField': 'field', 'Slider': 'slider', 'RangeSlider': 'slider', 'Checkbox': 'switch',
    'TriStateCheckbox': 'switch', 'Switch': 'switch', 'RadioButton': 'choice',
    'FilterChip': 'choice', 'AssistChip': 'button', 'InputChip': 'choice', 'SuggestionChip': 'button',
    'DropdownMenuItem': 'choice', 'NavigationBarItem': 'button', 'NavigationRailItem': 'button',
    'NavigationDrawerItem': 'button', 'clickable': 'button', 'combinedClickable': 'button',
    'selectable': 'choice', 'toggleable': 'switch', 'triStateToggleable': 'switch',
    'Surface': 'container', 'Canvas': 'graph', 'LazyColumn': 'scroll', 'LazyVerticalGrid': 'scroll',
    'verticalScroll': 'scroll', 'horizontalScroll': 'scroll', 'Dialog': 'page', 'AlertDialog': 'page',
    'ModalBottomSheet': 'page', 'DropdownMenu': 'page', 'pointerInput': 'gesture', 'SettingRow': 'button', 'WorkbenchRow': 'button',
    'WorkshopChoice': 'choice', 'SettingRowContent': 'button', 'DongleAction': 'button', 'DeviceChoice': 'choice', 'DongleChoice': 'choice', 'PreferenceChoice': 'choice',
}
FUNCTION_PAGES = {
    'TaskAction.kt': '/shared', 'DeviceAccessUi.kt': '/shared',
    'Conversation': '/library/conversation', 'ActionRail': '/library/conversation',
    'Composer': '/library/conversation', 'AttachmentTray': '/library/conversation',
    'Configuration': '/settings', 'Dialogs': '/library/conversations',
    'LibraryWorkspace': '/library', 'CaptureWorkspace': '/capture', 'DevicesScreen': '/devices',
    'HelperNameDialog': '/settings/helper-name', 'AppViewChooser': '/settings/app-view',
    'GarageAidScreen': '/home', 'WorkbenchHome': '/home', 'WorkbenchRow': '/home', 'WorkshopScreen': '/worklog',
    'SettingSheet': '/settings', 'SettingsDialog': '/settings/speech-recognition',
    'SettingsOverview': '/settings', 'SettingsWorkspacePage': '/settings/app-view',
    'SettingsAppearancePage': '/settings/appearance', 'SettingsPermissionsPage': '/settings/permissions',
    'StorageCachePage': '/settings/app-storage/cache', 'StorageDownloadsPage': '/settings/app-storage/downloads',
    'RecordingStoragePage': '/capture',
    'PhoneActivitySettings': '/settings/appearance/activity-status',
    'PhoneBluetoothPage': '/diagnostics/adapter/bluetooth',
    'PhoneVideoViewfinder': '/capture/video', 'VideoStatusPage': '/capture/video',
}

@dataclass
class Token:
    value: str
    start: int
    end: int
    string: bool = False


def tokens(text):
    """Kotlin lexical boundaries, including nested comments and braces inside strings."""
    result = []
    i = 0
    while i < len(text):
        if text[i].isspace():
            i += 1
            continue
        if text.startswith('//', i):
            end = text.find('\n', i)
            i = len(text) if end < 0 else end
            continue
        if text.startswith('/*', i):
            depth = 1
            i += 2
            while i < len(text) and depth:
                if text.startswith('/*', i): depth += 1; i += 2
                elif text.startswith('*/', i): depth -= 1; i += 2
                else: i += 1
            if depth: raise ValueError('Unclosed Kotlin comment')
            continue
        start = i
        if text.startswith('"""', i):
            end = text.find('"""', i + 3)
            if end < 0: raise ValueError('Unclosed Kotlin raw string')
            i = end + 3
            result.append(Token(text[start+3:end], start, i, True))
            continue
        if text[i] in ('"', "'"):
            quote = text[i]
            i += 1
            while i < len(text):
                if text[i] == '\\': i += 2
                elif text[i] == quote: i += 1; break
                else: i += 1
            result.append(Token(text[start+1:i-1], start, i, quote == '"'))
            continue
        match = re.match(r'[A-Za-z_][A-Za-z_0-9]*', text[i:])
        i += len(match[0]) if match else 1
        result.append(Token(text[start:i], start, i))
    return result


def paired(ts, begin):
    opening = ts[begin].value
    stack = [opening]
    ends = {')': '(', '}': '{', ']': '['}
    for index in range(begin+1, len(ts)):
        t = ts[index]
        if t.string: continue
        if t.value in ('(', '{', '['): stack.append(t.value)
        elif t.value in ends:
            if not stack or stack.pop() != ends[t.value]: raise ValueError('Unbalanced Kotlin source')
            if not stack: return index
    raise ValueError('Unbalanced Kotlin call')


def classify(name):
    if name in TYPES: return TYPES[name]
    if name.endswith('Button'): return 'button'
    return None


def slug(value):
    return re.sub(r'[^\w-]+', '-', value.lower()).strip('-')[:70] or 'widget'


def definitions(text, page, filename):
    ts = tokens(text)
    rows = []
    regions = []
    for match in re.finditer(r'@Composable\s+(?:(?:private|internal|public)\s+)*fun\s+(?:MainActivity\.)?(\w+)', text):
        start = next((i for i,t in enumerate(ts) if t.start >= match.end()), None)
        if start is None or ts[start].value != '(': continue
        body = paired(ts,start)+1
        while body < len(ts) and ts[body].value not in ('{','='): body += 1
        if body == len(ts): continue
        if ts[body].value == '{': end = ts[paired(ts,body)].end
        else:
            # Expression-bodied composables in this source use one physical line.
            end = text.find('\n',ts[body].end)
            if end < 0: end = len(text)
        marked = re.search(r'@AvailableIn\(UiAvailability\.WORKSHOP_ONLY\)\s*$', text[:match.start()]) is not None
        regions.append((match.start(), end, match[1], marked))
    workshop_ranges = []
    for i, token in enumerate(ts):
        if not token.string and token.value == 'if' and i + 1 < len(ts) and ts[i + 1].value == '(':
            condition_end = paired(ts, i + 1)
            condition = [t.value for t in ts[i + 2:condition_end]]
            if (condition[:6] == ['UiAvailability', '.', 'WORKSHOP_ONLY', '.', 'allows', '(']
                    and condition[-1:] == [')'] and condition[6:-1] in (['view'], ['prefs', '.', 'appView'])):
                start = condition_end + 1
                end = paired(ts, start) if ts[start].value == '{' else next(
                    (j for j in range(start, len(ts) - 1) if ts[j + 1].start >= text.find('\n', ts[start].start)),
                    len(ts) - 1,
                )
                workshop_ranges.append((ts[start].start, ts[end].end))
    seen = {}
    for i, token in enumerate(ts[:-1]):
        enclosing = [r for r in regions if r[0] <= token.start < r[1]]
        region = min(enclosing, key=lambda r: r[1] - r[0]) if enclosing else None
        function = region[2] if region else Path(filename).stem
        workshop_only = any(r[3] for r in enclosing) or any(a <= token.start < b for a, b in workshop_ranges)
        kind = None if token.string else classify(token.value)
        if kind is None or ts[i+1].value not in ('(', '{'): continue
        if i and ts[i-1].value == 'fun': continue
        end = paired(ts, i+1)
        if end+1 < len(ts) and ts[end+1].value == '{': end = paired(ts, end+1)
        call = ts[i+2:end]
        labels = []
        # Accessible names, labels and literal alternatives; user values are never in this build-time index.
        for j, t in enumerate(call):
            if t.value in ('Text', 'GarageAidIcon', 'contentDescription', 'label', 'title', 'name'):
                following = call[j+1:]
                for label in following[:8]:
                    if label.string and len(label.value) > 1:
                        clean = re.sub(r'\$\{.*?\}|\$[\w.]+', '{dynamic}', label.value)
                        if clean not in labels: labels.append(clean)
                        break
        if token.value in ('Text','BasicText') and call and call[0].string: labels.insert(0,call[0].value)
        if not labels:
            labels = [t.value for t in call if t.string and 1 < len(t.value) < 160][:2]
        name = ' / '.join(labels[:3]) if labels else re.sub(r'([a-z])([A-Z])', r'\1 \2', token.value)
        name = re.sub(r'\$\{.*?\}|\$[\w.]+', '{dynamic}', name)[:240]
        explanation = f'{name}. Native {kind} in {function}; inspect the mounted page for its current state and exact instance.'
        for j,t in enumerate(call):
            if t.value == 'uiHelp' and j+2 < len(call) and call[j+2].string:
                explanation = re.sub(r'\$\{.*?\}|\$[\w.]+', '{dynamic}', call[j+2].value)
        destination = FUNCTION_PAGES.get(function,page)
        if function == 'SettingSheet':
            if any(word in name.lower() for word in ('duration','file size','recording stops','recording limit')):
                destination = '/settings/video-limits'
            elif any(word in name.lower() for word in ('voice','speech','gemini')):
                destination = '/settings/voice'
        if filename == 'WorkbenchUi.kt' and function == 'WorkshopScreen':
            destination = '/clients' if 'client' in name.lower() else '/worklog'
        if filename == 'WorkbenchUi.kt' and function in ('WorkshopForm', 'WorklogFiltersDialog', 'WorklogJobRow', 'ClientFiltersDialog'):
            workshop_only = True
            if function == 'ClientFiltersDialog':
                destination = '/clients'
        if filename == 'WorkshopAdapters.kt' and function == 'AdapterIdentity':
            destination = '/diagnostics/adapter'
        if destination == '/shared': destination = '/home'
        code = text[token.start:ts[end].end]
        identity = hashlib.sha256((function+'|'+code).encode()).hexdigest()[:12]
        occurrence = seen.get(identity,0); seen[identity] = occurrence+1
        path = f'{destination}/definitions/{slug(function)}/{slug(name)}~{identity}' + (f'-{occurrence}' if occurrence else '')
        rows.append({'path':path,'name':name,'type':'definition','widget_type':kind,
                     'description':explanation,'open_path':destination,'mounted':False,
                     'source':filename,'definition_id':identity,
                     'availability':'WORKSHOP_ONLY' if workshop_only else 'EVERY_VIEW'})
    return rows


# These controls also live on pages shared with Personal. Their definitions must carry the gate.
WORKSHOP_CONTROLS = {
    'Clients', 'Worklog', 'Client (optional)', 'Adapters', 'Register adapter', 'New job', 'Add client',
    'Add work entry', 'Save entry', 'Save job', 'Save job status', 'In use',
}


def check_availability(rows):
    for row in rows:
        if (WORKSHOP_CONTROLS.intersection(row['name'].split(' / ')) or row['open_path'].split('/')[1] in ('clients', 'worklog')
                or row['open_path'].startswith('/diagnostics/adapter/registered')):
            if row['availability'] != 'WORKSHOP_ONLY':
                raise ValueError(f"Workshop control exposed in Personal: {row['source']} ({row['name']})")


def catalog(root=ROOT):
    rows = []
    files = []
    for source in sorted((root/SOURCE).rglob('*.kt')):
        text = source.read_text()
        if '@Composable' not in text:
            continue
        relative = source.relative_to(root/SOURCE)
        if source.name not in PAGES:
            raise ValueError(f'Unclassified native UI file: {relative}; add its page to PAGES')
        page = PAGES[source.name]
        if page is None:
            continue
        if relative.parts[:2] not in (('ui', 'phone'), ('ui', 'tablet')):
            raise ValueError(f'Native UI file needs a device family: {relative}')
        family = relative.parts[1]
        found = definitions(text, page, source.name)
        files.append({'source': str(relative), 'page': page, 'widgets': len(found)})
        for row in found:
            row['path'] = row['path'].replace('/definitions/', f'/definitions/{family}/', 1)
            row['source'] = str(relative)
            row['family'] = family
        rows.extend(found)
    if len({r['path'] for r in rows}) != len(rows): raise ValueError('Duplicate UI definition paths')
    check_availability(rows)
    return {'schema_version':2,'files':files,'definitions':rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true')
    args = parser.parse_args()
    value = json.dumps(catalog(),ensure_ascii=False,indent=2)+'\n'
    if args.check:
        if not (ROOT/ASSET).exists() or (ROOT/ASSET).read_text() != value:
            raise SystemExit('Native UI coverage is stale. Run python3 scripts/ui_catalog.py and commit the generated asset.')
    else:
        (ROOT/ASSET).write_text(value)
    print(f'Native UI definitions: {len(json.loads(value)["definitions"])}; all composable sources classified.')

if __name__ == '__main__': main()
