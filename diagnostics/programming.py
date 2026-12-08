"""Local owner-operated, exact Speeduino programming workflow.

AI/helper can inspect plans; only this separate local CLI authorizes/executes.
See PROGRAMMING.md for supported bench topology, source and recovery limits.
"""
import argparse
from contextlib import contextmanager
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import tempfile

from .programming_transport import APP, FLASH, PAGE, EEPROM, WRITE_END, Bootloader, SerialLink, Simulator

PROFILE_PATH = Path(__file__).with_name('programming_sources.json')
PREREQUISITES = [
    'I own or am authorized to program this exact ECU',
    'Speeduino v0.4 board with stock Arduino Mega2560 R3 and stock 16U2 USB bridge',
    'Engine stopped; ECU is on an isolated bench; injectors coils fuel pump and actuators disconnected',
    'Stable regulated bench power and USB; no vehicle cranking or battery charger cycling',
    'Stock DTR reset path tested; reset-control modifications absent; local manual reset access available',
    'EEPROM calibration exported separately and reviewed; no tune migration requested',
    'I can keep this session backup and recover by stock bootloader reset; ISP service is separate if bootloader is damaged',
]


def digest(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, separators=(',', ':'), ensure_ascii=True).encode()


def profile():
    return json.loads(PROFILE_PATH.read_text())


def ihex(data, size=APP, start_address=None):
    """Strict checksummed Intel HEX; no overlaps, start vectors or boot writes."""
    output = bytearray(b'\xff' * size)
    seen = set()
    upper = 0
    ended = False
    for line in data.decode('ascii').splitlines():
        if ended or not line.startswith(':') or len(line) > 523:
            raise ValueError('Invalid HEX framing')
        raw = bytes.fromhex(line[1:])
        if len(raw) < 5 or raw[0] + 5 != len(raw) or sum(raw) & 255:
            raise ValueError('Invalid HEX record length/checksum')
        length, address, kind = raw[0], int.from_bytes(raw[1:3], 'big'), raw[3]
        payload = raw[4:-1]
        if kind == 0:
            address += upper
            if address + length > size or any(i in seen for i in range(address, address + length)):
                raise ValueError('HEX overlap or outside application')
            output[address:address + length] = payload
            seen.update(range(address, address + length))
        elif kind in (2, 4) and length == 2 and address == 0:
            upper = int.from_bytes(payload, 'big') << (4 if kind == 2 else 16)
        elif kind == 3 and length == 4 and address == 0 and start_address is not None:
            if (int.from_bytes(payload[:2], 'big') << 4) + int.from_bytes(payload[2:], 'big') != start_address:
                raise ValueError('Unexpected HEX start address')
        elif kind == 1 and length == 0 and address == 0:
            ended = True
        else:
            raise ValueError('Unsupported HEX record')
    if not ended or not seen:
        raise ValueError('Missing HEX EOF or application bytes')
    return bytes(output)


def validate_image(data):
    p = profile()
    sha = digest(data)
    matches = [v for v in p['images'] if v['sha256'] == sha]
    if len(data) != APP or len(matches) != 1 or data[WRITE_END:] != b'\xff' * (APP - WRITE_END):
        raise ValueError('Image is not an exact reviewed Speeduino build')
    return matches[0]


def save(folder, name, data):
    """Atomic replace with file and containing directory fsync before device IO."""
    folder = Path(folder)
    fd, temporary = tempfile.mkstemp(prefix='.' + name, dir=folder)
    try:
        with os.fdopen(fd, 'wb') as handle:
            handle.write(data)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(temporary, folder / name)
        directory = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(directory)
        finally:
            os.close(directory)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


def sync_storage(folder, names):
    """Flush retained files and each directory entry through filesystem root.

    The owner may have just created PRIVATE_RUNTIME and programming-sessions,
    or copied a session. Child-directory fsync alone does not persist its entry
    in its parent. Every failure propagates before any programming attempt.
    """
    folder = Path(folder).resolve()
    for name in names:
        with (folder / name).open('rb') as handle:
            os.fsync(handle.fileno())
    for directory in (folder, *folder.parents):
        fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


def save_json(folder, name, value):
    save(folder, name, canonical(value))


@contextmanager
def locked(folder):
    try:
        import fcntl
    except ImportError as error:
        raise ValueError('Owner programming operations require Linux; read-only plan inspection remains available') from error
    # Nonblocking exclusive session lock prevents owner/AI double launches.
    with open(Path(folder) / '.lock', 'a+b') as handle:
        fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def load(folder):
    folder = Path(folder)
    plan = json.loads((folder / 'plan.json').read_text())
    body = plan['plan']
    if plan['sha256'] != digest(canonical(body)) or body['profile_sha256'] != digest(PROFILE_PATH.read_bytes()):
        raise ValueError('Plan/profile integrity mismatch')
    artifacts = {}
    for name, expected in body['artifacts'].items():
        if name not in ('backup.bin', 'target.bin', 'eeprom.bin', 'bootloader.bin'):
            raise ValueError('Unexpected artifact name')
        data = (folder / name).read_bytes()
        if digest(data) != expected:
            raise ValueError('Artifact changed: ' + name)
        artifacts[name] = data
    if set(artifacts) != {'backup.bin', 'target.bin', 'eeprom.bin', 'bootloader.bin'}:
        raise ValueError('Missing backup artifacts')
    before = validate_image(artifacts['backup.bin'])
    after = validate_image(artifacts['target.bin'])
    if before['version'] != body['before']['version'] or after['version'] != body['after']['version']:
        raise ValueError('Image identity changed')
    if len(artifacts['eeprom.bin']) != EEPROM or digest(artifacts['bootloader.bin']) != profile()['bootloader']['sha256']:
        raise ValueError('Invalid backup geometry/bootloader')
    return plan, artifacts


def inspect(folder):
    """Read-only AI/helper evidence; no arbitrary path is exposed by ordinary MCP."""
    plan, _ = load(folder)
    result = {'plan': plan, 'state': json.loads((Path(folder) / 'state.json').read_text()),
              'limits': profile()['limits'], 'automatic_execution': False}
    for name in ('simulation.json', 'consent.json'):
        if (Path(folder) / name).is_file():
            result[name[:-5]] = json.loads((Path(folder) / name).read_text())
    return result



def inspect_registered(root, session_name):
    import re
    if not isinstance(session_name, str) or not re.fullmatch(r'[a-zA-Z0-9_-]{1,64}', session_name):
        raise ValueError('Session basename required')
    base = Path(root) / 'programming-sessions'
    folder = base / session_name
    if base.is_symlink() or folder.is_symlink() or not folder.is_dir():
        raise ValueError('Owner-prepared session directory required')
    for name in ('plan.json', 'state.json', 'backup.bin', 'target.bin', 'eeprom.bin', 'bootloader.bin', 'simulation.json', 'consent.json'):
        path = folder / name
        if path.is_symlink() or (path.exists() and (not path.is_file() or path.stat().st_size > 2 * 1024 * 1024)):
            raise ValueError('Invalid owner-prepared session file')
    return inspect(folder)


def prepare(folder, target, link, controller, port, acknowledgements):
    if acknowledgements != PREREQUISITES or not controller.strip() or not port.strip():
        raise ValueError('Exact bench prerequisites and owner asset/port identification required')
    folder = Path(folder)
    if any((parent / 'source-pack-manifest.json').is_file() for parent in folder.resolve().parents):
        raise ValueError('Private programming session cannot be created inside an immutable public source pack')
    if folder.is_symlink() or folder.exists() or not folder.parent.is_dir():
        raise ValueError('Create the private parent directory first; session destination must not exist')
    after = validate_image(target)
    runtime = link.application_identity()
    link.reset_bootloader()
    boot = Bootloader(link)
    identity = boot.identify()
    flash = boot.read(0, FLASH)
    eeprom = boot.read(0, EEPROM, eeprom=True)
    before = validate_image(flash[:APP])
    if eeprom[306] != 3:
        raise ValueError('EEPROM board mapping3 (Speeduino v0.4) required')
    if eeprom[0] != profile()['eeprom']['required_byte_zero']:
        raise ValueError('EEPROM schema24 required; migration is outside this workflow')
    if runtime != before['runtime'] or digest(flash[APP:]) != profile()['bootloader']['sha256']:
        raise ValueError('Unknown installed software or bootloader; do not program')
    folder = Path(folder)
    folder.mkdir(mode=0o700)  # Refuse reuse/overwrite of any existing session.
    for name, data in [('backup.bin', flash[:APP]), ('target.bin', target), ('eeprom.bin', eeprom), ('bootloader.bin', flash[APP:])]:
        save(folder, name, data)
    changed = [{'address': n, 'before_sha256': digest(flash[n:n + PAGE]), 'after_sha256': digest(target[n:n + PAGE]),
                'changed_bytes': sum(a != b for a, b in zip(flash[n:n + PAGE], target[n:n + PAGE]))}
               for n in range(0, APP, PAGE) if flash[n:n + PAGE] != target[n:n + PAGE]]
    body = {'family': profile()['family'], 'profile_sha256': digest(PROFILE_PATH.read_bytes()),
            'controller': controller, 'port': port, 'mode': link.mode, 'identity': identity, 'before': before,
            'after': after, 'runtime_before': runtime, 'prerequisites': acknowledgements,
            'artifacts': {name: digest((folder / name).read_bytes()) for name in ('backup.bin', 'target.bin', 'eeprom.bin', 'bootloader.bin')},
            'changed_pages': changed, 'write_range': [0, WRITE_END], 'page_size': PAGE,
            'recovery': 'After explicit owner resume: reset bootloader, reconcile actual pages, restart sequentially from zero; never retry uncertain page in current session',
            'preserved': ['EEPROM calibration', 'bootloader', 'application tail 245760..253951'],
            'steps': ['backup and source identity', 'review plan/checksums/diff', 'packet simulator with interruption recovery',
                      'local owner consent', 'local opt-in attempt', 'page readback', 'whole flash/EEPROM verification', 'reset and exact Q/S identity'],
            'created': datetime.now(timezone.utc).isoformat()}
    save_json(folder, 'plan.json', {'plan': body, 'sha256': digest(canonical(body))})
    save_json(folder, 'state.json', {'phase': 'prepared', 'completed': 0, 'pending': None, 'attempt': 0})
    sync_storage(folder, (*body['artifacts'], 'plan.json', 'state.json'))
    # No explicit leave command here. Stock bootloader UART idle timeout can
    # nevertheless start old/partial application code; bench isolation is mandatory.
    return inspect(folder)


def _reconcile(current, original, target, state):
    count = WRITE_END // PAGE
    completed, pending = state['completed'], state['pending']
    verified, uncertain = state.get('verified', []), state.get('uncertain', [])
    if (not isinstance(verified, list) or not isinstance(uncertain, list) or
            any(type(n) is not int or not 0 <= n < count for n in verified + uncertain) or
            len(set(verified)) != len(verified) or len(set(uncertain)) != len(uncertain) or
            set(verified) & set(uncertain) or not 0 <= completed <= count or
            pending not in (None, completed) or (pending is not None and pending not in uncertain)):
        raise ValueError('Invalid durable per-page progress geometry')
    for page in range(APP // PAGE):
        start, end = page * PAGE, (page + 1) * PAGE
        if page in uncertain:
            continue  # Only a page with durable pre-write intent may be torn.
        expected = target if page in verified else original
        if current[start:end] != expected[start:end]:
            raise ValueError('Unexpected device contents outside durably uncertain pages; refuse resume')


def _attempt(folder, link, plan, artifacts, state):
    target = artifacts['target.bin']
    link.reset_bootloader()  # Always reset the source bootloader erase cursor.
    boot = Bootloader(link)
    if boot.identify() != plan['plan']['identity']:
        raise ValueError('Controller boot identity changed')
    current = boot.read(0, FLASH)
    if current[APP:] != artifacts['bootloader.bin'] or boot.read(0, EEPROM, eeprom=True) != artifacts['eeprom.bin']:
        raise ValueError('Bootloader/calibration changed; refuse write')
    _reconcile(current[:APP], artifacts['backup.bin'], target, state)
    state.update(phase='writing', completed=0, pending=None, attempt=state['attempt'] + 1)
    save_json(folder, 'state.json', state)
    for n in range(0, WRITE_END, PAGE):
        page = n // PAGE
        state['pending'] = page
        state['verified'] = sorted(set(state.get('verified', [])) - {page})
        state['uncertain'] = sorted(set(state.get('uncertain', [])) | {page})
        save_json(folder, 'state.json', state)  # Durable intent BEFORE the only flash write.
        boot.program_page(n, target[n:n + PAGE])
        if boot.read(n, PAGE) != target[n:n + PAGE]:
            raise ValueError('Page readback mismatch')
        state.update(completed=page + 1, pending=None,
                     verified=sorted(set(state['verified']) | {page}),
                     uncertain=sorted(set(state['uncertain']) - {page}))
        save_json(folder, 'state.json', state)
    state['phase'] = 'verifying'
    save_json(folder, 'state.json', state)
    actual = boot.read(0, FLASH)
    if actual != target + artifacts['bootloader.bin'] or boot.read(0, EEPROM, eeprom=True) != artifacts['eeprom.bin']:
        raise ValueError('Final application/bootloader/EEPROM readback mismatch')
    state['phase'] = 'resetting'
    save_json(folder, 'state.json', state)
    boot.leave()
    # Stock bootloader waits for its UART transmit to finish and jumps to app.
    if link.mode == 'live':
        import time
        time.sleep(3)
    if link.application_identity() != plan['plan']['after']['runtime']:
        raise ValueError('Post-reset software identity mismatch; bench must remain isolated')
    state.update(phase='complete', pending=None, flash_sha256=digest(actual), runtime_after=plan['plan']['after']['runtime'])
    save_json(folder, 'state.json', state)
    return state


def authorize(folder, *, owner, operation, phrase):
    """Local owner only. Not registered as an AI/diagnostic operation."""
    with locked(folder):
        plan, _ = load(folder)
        state = json.loads((Path(folder) / 'state.json').read_text())
        evidence = json.loads((Path(folder) / 'simulation.json').read_text())
        if evidence['plan_sha256'] != plan['sha256'] or evidence['passed'] is not True or evidence['executor_sha256'] != executor_digest():
            raise ValueError('Run current packet simulator first')
        expected = 'PROGRAM ' + plan['sha256'] if operation == 'start' else 'RESTART FROM PAGE ZERO ' + plan['sha256']
        if operation not in ('start', 'resume') or phrase != expected or not owner.strip():
            raise ValueError('Explicit owner phrase and identity required')
        if (operation == 'start' and state['phase'] != 'prepared') or (operation == 'resume' and state['phase'] not in ('writing', 'verifying', 'resetting', 'interrupted')):
            raise ValueError('Operation does not match durable state')
        consent = {'owner': owner, 'operation': operation, 'plan_sha256': plan['sha256'],
                   'state_sha256': digest(canonical(state)), 'simulation_sha256': digest(canonical(evidence)),
                   'executor_sha256': executor_digest(), 'mode': plan['plan']['mode'], 'controller': plan['plan']['controller'],
                   'port': plan['plan']['port'], 'created': datetime.now(timezone.utc).isoformat()}
        save_json(folder, 'consent.json', consent)
        return consent


def executor_digest():
    from . import programming_transport
    return digest(Path(__file__).read_bytes() + Path(programming_transport.__file__).read_bytes())


def execute(folder, link, *, operation, port, controller):
    with locked(folder):
        plan, artifacts = load(folder)
        state = json.loads((Path(folder) / 'state.json').read_text())
        consent = json.loads((Path(folder) / 'consent.json').read_text())
        evidence = json.loads((Path(folder) / 'simulation.json').read_text())
        body = plan['plan']
        if state['phase'] == 'complete':
            return state  # Accepted completion is never replayed.
        if (operation != consent['operation'] or consent['plan_sha256'] != plan['sha256'] or
                consent['state_sha256'] != digest(canonical(state)) or consent['executor_sha256'] != executor_digest() or
                consent['simulation_sha256'] != digest(canonical(evidence)) or
                (link.mode, port, controller) != (body['mode'], body['port'], body['controller'])):
            raise ValueError('Consent does not bind this attempt/controller/artifact/state')
        if operation == 'start' and state['phase'] != 'prepared':
            raise ValueError('Interrupted operation requires separately authorized resume')
        if operation == 'resume' and state['phase'] not in ('writing', 'verifying', 'resetting', 'interrupted'):
            raise ValueError('No interrupted operation to resume')
        sync_storage(folder, (*artifacts, 'plan.json', 'state.json', 'simulation.json', 'consent.json'))
        try:
            return _attempt(folder, link, plan, artifacts, state)
        except BaseException as error:
            state.update(phase='interrupted', error=type(error).__name__ + ': ' + str(error))
            save_json(folder, 'state.json', state)
            raise


def simulate(folder):
    """Dry run with actual plan artifacts; separate local scratch journals."""
    with locked(folder):
        plan, artifacts = load(folder)
        identities = {item['sha256']: item['runtime'] for item in profile()['images']}
        cases = []
        for fault in (None, 'before', 'torn', 'after'):
            with tempfile.TemporaryDirectory() as temporary:
                link = Simulator(artifacts['backup.bin'], artifacts['bootloader.bin'], artifacts['eeprom.bin'], identities)
                link.fault_page, link.fault = 17, fault
                state = {'phase': 'prepared', 'completed': 0, 'pending': None, 'attempt': 0}
                if fault:
                    try:
                        _attempt(temporary, link, plan, artifacts, state)
                    except TimeoutError:
                        pass
                    else:
                        raise ValueError('Fault was not detected')
                    uncertain = state['pending']
                    link.idle_timeout()
                    started = not link.in_bootloader
                    link.fault = None
                    _attempt(temporary, link, plan, artifacts, state)
                    cases.append({'fault': fault, 'uncertain_page': uncertain, 'resumed_from': 0, 'idle_started_application': started, 'complete': state['phase'] == 'complete'})
                else:
                    _attempt(temporary, link, plan, artifacts, state)
                    cases.append({'fault': None, 'complete': state['phase'] == 'complete'})
                if bytes(link.flash) != artifacts['target.bin'] + artifacts['bootloader.bin'] or link.eeprom != artifacts['eeprom.bin']:
                    raise ValueError('Simulator final memory mismatch')
        with tempfile.TemporaryDirectory() as temporary:
            link = Simulator(artifacts['backup.bin'], artifacts['bootloader.bin'], artifacts['eeprom.bin'], identities)
            state = {'phase': 'prepared', 'completed': 0, 'pending': None, 'attempt': 0}
            for page, fault in ((17, 'torn'), (5, 'after'), (25, 'before')):
                link.fault_page, link.fault = page, fault
                try:
                    _attempt(temporary, link, plan, artifacts, state)
                except TimeoutError:
                    link.idle_timeout()
                else:
                    raise ValueError('Repeated interruption was not detected')
            link.fault = None
            _attempt(temporary, link, plan, artifacts, state)
            cases.append({'fault': 'repeated_17_torn_5_lost_ack_25_before', 'resumed_from': 0,
                          'complete': state['phase'] == 'complete', 'remaining_uncertain_pages': state['uncertain']})
        result = {'plan_sha256': plan['sha256'], 'executor_sha256': executor_digest(), 'passed': True, 'cases': cases,
                  'scope': 'Generated packet/memory bootloader model; no AVR application execution, electrical or physical validation'}
        save_json(folder, 'simulation.json', result)
        return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('operation', choices=['profile', 'inspect', 'prepare', 'simulate', 'authorize', 'start', 'resume'])
    parser.add_argument('--session', type=Path)
    parser.add_argument('--hex', type=Path)
    parser.add_argument('--port')
    parser.add_argument('--controller')
    parser.add_argument('--owner')
    parser.add_argument('--resume', action='store_true')
    args = parser.parse_args(argv)
    if args.operation == 'profile':
        result = profile()
    elif args.session is None:
        parser.error('--session required')
    elif args.operation == 'inspect':
        result = inspect(args.session)
    elif args.operation == 'simulate':
        result = simulate(args.session)
    elif args.operation == 'authorize':
        result = authorize(args.session, owner=args.owner or '', operation='resume' if args.resume else 'start', phrase=input('Type exact plan-bound owner phrase from PROGRAMMING.md: '))
    else:
        if not args.port or not args.controller:
            parser.error('--port and --controller required')
        acknowledgements = []
        if args.operation == 'prepare':
            if not args.hex:
                parser.error('--hex required')
            for prerequisite in PREREQUISITES:
                if input(prerequisite + ' [type YES]: ') != 'YES':
                    parser.error('Bench prerequisite declined')
                acknowledgements.append(prerequisite)
        # For execution validate all durable gates BEFORE opening/resetting hardware.
        # Use a deferred connection so execute acquires lock and validates consent first.
        class DeferredLink:
            mode = 'live'
            _link = None
            def __getattr__(self, name):
                if self._link is None:
                    self._link = SerialLink(args.port)
                return getattr(self._link, name)
            def close(self):
                if self._link is not None:
                    self._link.close()
        link = DeferredLink()
        try:
            if args.operation == 'prepare':
                result = prepare(args.session, ihex(args.hex.read_bytes()), link, args.controller, args.port, acknowledgements)
            else:
                result = execute(args.session, link, operation=args.operation, port=args.port, controller=args.controller)
        finally:
            link.close()
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
