"""Generated packet/memory tests; fixture hashes never enable production images."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import programming as p
from diagnostics.programming_transport import APP, FLASH, WRITE_END, PAGE, Bootloader, Simulator, frame, unframe


class ProgrammingTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.folder = self.root / 'session'
        self.before = b'\xaa' * WRITE_END + b'\xff' * (APP - WRITE_END)
        self.after = b'\x55' * WRITE_END + b'\xff' * (APP - WRITE_END)
        self.boot = bytes(range(256)) * 32
        self.eeprom = bytes((24,)) + b'\x01' * 305 + b'\x03' + b'\x01' * (4096 - 307)
        self.profile = p.profile()
        self.profile['bootloader']['sha256'] = p.digest(self.boot)
        for item, data in zip(self.profile['images'], (self.before, self.after)):
            item['sha256'] = p.digest(data)
        self.path = self.root / 'profile.json'
        self.path.write_text(json.dumps(self.profile))
        mock = patch.object(p, 'PROFILE_PATH', self.path)
        mock.start()
        self.addCleanup(mock.stop)
        self.identities = {i['sha256']: i['runtime'] for i in self.profile['images']}
        self.link = Simulator(self.before, self.boot, self.eeprom, self.identities)

    def prepare(self):
        return p.prepare(self.folder, self.after, self.link, 'bench ECU 44', 'usb-stock-16u2', p.PREREQUISITES)

    def consent(self, operation='start'):
        plan, _ = p.load(self.folder)
        phrase = ('PROGRAM ' if operation == 'start' else 'RESTART FROM PAGE ZERO ') + plan['sha256']
        return p.authorize(self.folder, owner='Owner', operation=operation, phrase=phrase)

    def execute_op(self, operation='start'):
        return p.execute(self.folder, self.link, operation=operation, port='usb-stock-16u2', controller='bench ECU 44')

    def ready(self):
        self.prepare()
        p.simulate(self.folder)
        self.consent()

    def test_source_packet_signature_uses_index_at_offset_four(self):
        class Golden:
            def exchange(_, request):
                payload = unframe(request, request[1])
                if payload[0] == 1:
                    return frame(request[1], b'\x01\x00\x08AVRISP_2')
                if payload[0] == 0x1b:
                    # Source msgBuffer[4], independent of Simulator implementation.
                    return frame(request[1], bytes((0x1b, 0, (0x1e, 0x98, 1)[payload[4]], 0)))
                if payload[0] == 0x18:
                    value = 0xfd if payload[2:4] == b'\x50\x08' else 0xff if payload[2:4] == b'\x50\x00' else 0xd8
                    return frame(request[1], bytes((0x18, 0, value, 0)))
                return frame(request[1], b'\x1a\x00\x0f\x00')
        self.assertEqual(Bootloader(Golden()).identify()['signature'], '1e9801')

    def test_packet_checksums_sequences_and_lengths(self):
        request = frame(1, b'\x06\x00\x01\x80\x00')
        self.assertEqual(request.hex(), '1b0100050e060001800096')
        self.assertEqual(unframe(request, 1), b'\x06\x00\x01\x80\x00')
        for broken in (request[:-1], request[:-1] + bytes((request[-1] ^ 1,)), bytes((0,)) + request[1:]):
            with self.assertRaises(ValueError):
                unframe(broken, 1)
        with self.assertRaises(ValueError):
            unframe(request, 2)

    def test_dry_run_is_required_and_does_not_write_original(self):
        self.prepare()
        with self.assertRaises(FileNotFoundError):
            self.consent()
        evidence = p.simulate(self.folder)
        self.assertEqual(self.link.writes, [])
        self.assertEqual(len(evidence['cases']), 5)
        self.assertTrue(all(c['complete'] for c in evidence['cases']))
        self.assertEqual(p.inspect(self.folder)['state']['phase'], 'prepared')

    def test_full_program_readback_postreset_and_idempotent_completion(self):
        self.ready()
        result = self.execute_op()
        self.assertEqual(result['phase'], 'complete')
        self.assertEqual(bytes(self.link.flash), self.after + self.boot)
        self.assertEqual(self.link.eeprom, self.eeprom)
        self.assertEqual(self.link.writes, list(range(WRITE_END // PAGE)))
        self.execute_op()
        self.assertEqual(len(self.link.writes), WRITE_END // PAGE)

    def test_lost_ack_torn_and_prewrite_fault_require_explicit_resume(self):
        # Stimulates actual packets at the uncertain page, with durable journal intent.
        for fault in ('before', 'torn', 'after'):
            with self.subTest(fault=fault):
                self.folder = self.root / fault
                self.link = Simulator(self.before, self.boot, self.eeprom, self.identities)
                self.ready()
                self.link.fault_page, self.link.fault = 17, fault
                with self.assertRaises(TimeoutError):
                    self.execute_op()
                state = p.inspect(self.folder)['state']
                self.assertEqual((state['phase'], state['completed'], state['pending']), ('interrupted', 17, 17))
                with self.assertRaises(ValueError):
                    self.execute_op()
                self.link.fault = None
                self.consent('resume')
                writes_before = len(self.link.writes)
                self.assertEqual(self.execute_op('resume')['phase'], 'complete')
                self.assertEqual(self.link.writes[writes_before], 0)
                self.assertEqual(bytes(self.link.flash), self.after + self.boot)

    def test_repeated_interrupted_restarts_preserve_prior_page_evidence(self):
        self.ready()
        operation = 'start'
        for page, fault in ((17, 'torn'), (5, 'after'), (25, 'before')):
            self.link.fault_page, self.link.fault = page, fault
            with self.assertRaises(TimeoutError):
                self.execute_op(operation)
            state = p.inspect(self.folder)['state']
            self.assertIn(page, state['uncertain'])
            if page == 5:
                self.assertIn(17, state['uncertain'])
                self.assertIn(16, state['verified'])
            self.consent('resume')
            operation = 'resume'
        self.link.fault = None
        self.assertEqual(self.execute_op('resume')['phase'], 'complete')
        self.assertEqual(bytes(self.link.flash), self.after + self.boot)
        self.assertEqual(p.inspect(self.folder)['state']['uncertain'], [])

    def test_resume_refuses_changed_confirmed_page_suffix_calibration_or_boot(self):
        self.ready()
        self.link.fault_page, self.link.fault = 17, 'after'
        with self.assertRaises(TimeoutError):
            self.execute_op()
        self.link.fault = None
        for area in ('confirmed', 'suffix', 'eeprom', 'boot'):
            flash, eeprom = self.link.flash[:], self.link.eeprom
            if area == 'eeprom':
                self.link.eeprom = b'\x00' * 4096
            else:
                at = {'confirmed': 0, 'suffix': 25 * PAGE, 'boot': APP}[area]
                self.link.flash[at] ^= 1
            self.consent('resume')
            writes = len(self.link.writes)
            with self.assertRaises(ValueError):
                self.execute_op('resume')
            self.assertEqual(len(self.link.writes), writes)
            self.link.flash, self.link.eeprom = flash, eeprom

    def test_postreset_identity_failure_is_interruption_not_success(self):
        self.ready()
        self.link.bad_identity = True
        with self.assertRaisesRegex(ValueError, 'Post-reset'):
            self.execute_op()
        self.assertEqual(p.inspect(self.folder)['state']['phase'], 'interrupted')
        self.link.bad_identity = False
        self.consent('resume')
        self.assertEqual(self.execute_op('resume')['phase'], 'complete')

    def test_plan_image_port_mode_state_and_owner_consent_binding(self):
        self.ready()
        for kwargs in ({'port': 'other', 'controller': 'bench ECU 44'}, {'port': 'usb-stock-16u2', 'controller': 'other'}):
            with self.assertRaises(ValueError):
                p.execute(self.folder, self.link, operation='start', **kwargs)
        with self.assertRaises(ValueError):
            p.authorize(self.folder, owner='Owner', operation='start', phrase='yes')
        self.link.mode = 'live'
        with self.assertRaises(ValueError):
            self.execute_op()
        self.assertFalse(self.link.writes)
        self.link.mode = 'simulator'
        (self.folder / 'target.bin').write_bytes(self.before)
        with self.assertRaisesRegex(ValueError, 'Artifact changed'):
            self.execute_op()
        self.assertFalse(self.link.writes)

    def test_unknown_installed_software_bootloader_eeprom_and_prerequisites_rejected(self):
        for area in ('software', 'runtime', 'boot', 'eeprom', 'prerequisites'):
            with self.subTest(area=area):
                self.link = Simulator(self.before, self.boot, self.eeprom, self.identities)
                if area == 'software': self.link.flash[0] ^= 1
                if area == 'runtime': self.link.bad_identity = True
                if area == 'boot': self.link.flash[APP] ^= 1
                if area == 'eeprom': self.link.eeprom = b'\x00' * 4096
                with self.assertRaises(ValueError):
                    p.prepare(self.folder, self.after, self.link, 'bench ECU 44', 'usb-stock-16u2', [] if area == 'prerequisites' else p.PREREQUISITES)
                self.assertFalse(self.folder.exists())
                self.assertFalse(self.link.writes)

    def test_far_flash_and_sequential_erase_cursor_are_real_model_constraints(self):
        self.link.reset_bootloader()
        boot = Bootloader(self.link)
        boot.identify()
        self.assertEqual(boot.read(APP, FLASH - APP), self.boot)
        self.assertEqual(boot.read(0x20000, PAGE), self.before[0x20000:0x20100])
        # Skipping to page17 erases page0, so writing ones cannot repair target17.
        boot.program_page(17 * PAGE, b'\xff' * PAGE)
        self.assertEqual(self.link.flash[:PAGE], b'\xff' * PAGE)
        self.assertEqual(self.link.flash[17 * PAGE:18 * PAGE], b'\xaa' * PAGE)
        with self.assertRaises(ValueError):
            boot.program_page(WRITE_END, b'\x00' * PAGE)

    def test_idle_timeout_can_start_partial_application_and_resume_resets(self):
        self.ready()
        self.link.fault_page, self.link.fault = 17, 'torn'
        with self.assertRaises(TimeoutError):
            self.execute_op()
        self.link.idle_timeout()
        self.assertFalse(self.link.in_bootloader)
        with self.assertRaises(TimeoutError):
            Bootloader(self.link).identify()
        self.assertEqual(self.link.application_identity()['Q'], 'unbootable')
        self.link.fault = None
        self.consent('resume')
        self.assertEqual(self.execute_op('resume')['phase'], 'complete')

    def test_no_mcp_authorize_or_execute_and_owner_sessions_cannot_escape(self):
        from diagnostics import mcp
        names = [t['name'] for t in mcp.TOOLS]
        self.assertIn('diagnostic_programming_plan', names)
        all_names = names + [t['name'] for t in mcp.CAPTURE_TOOLS]
        self.assertEqual(len(all_names), len(set(all_names)))
        self.assertFalse(any('programming' in n and n != 'diagnostic_programming_plan' for n in names))
        self.prepare()
        registered = self.root / 'programming-sessions'
        registered.mkdir()
        self.folder.rename(registered / 'owner44')
        self.assertEqual(p.inspect_registered(self.root, 'owner44')['state']['phase'], 'prepared')
        for name in ('../owner44', '/tmp', '', 'a/b'):
            with self.assertRaises(ValueError):
                p.inspect_registered(self.root, name)
        (registered / 'alias').symlink_to(registered / 'owner44')
        with self.assertRaises(ValueError):
            p.inspect_registered(self.root, 'alias')

    def test_prepare_rejects_missing_parent_or_existing_destination_before_hardware(self):
        with patch.object(self.link, 'application_identity', side_effect=AssertionError('hardware accessed')):
            dangling = self.root / 'dangling-session'
            dangling.symlink_to(self.root / 'absent-session')
            for folder in (self.root / 'missing-parent' / 'session', self.root, dangling):
                with self.assertRaisesRegex(ValueError, 'private parent directory'):
                    p.prepare(folder, self.after, self.link, 'bench ECU 44', 'usb-stock-16u2', p.PREREQUISITES)
        self.assertFalse(self.link.writes)

    def test_mcp_private_runtime_plan_preserves_immutable_public_pack(self):
        from diagnostics import mcp, source_pack
        store = self.root / 'public-packs'
        source_pack.prepare(store)
        public = Path(source_pack.status(store)['root'])
        self.assertEqual(source_pack.verify(public)['status'], 'verified')
        snapshot = {str(path.relative_to(public)): p.digest(path.read_bytes())
                    for path in public.rglob('*') if path.is_file()}
        with patch.object(self.link, 'application_identity', side_effect=AssertionError('hardware accessed')):
            with self.assertRaisesRegex(ValueError, 'immutable public source pack'):
                p.prepare(public / 'owner-session', self.after, self.link, 'bench ECU 44', 'usb-stock-16u2', p.PREREQUISITES)
        self.prepare()
        private = self.root / 'private-runtime'
        sessions = private / 'programming-sessions'
        sessions.mkdir(parents=True)
        self.folder.rename(sessions / 'owner44')
        result = mcp.call('diagnostic_programming_plan', {'session_name': 'owner44'},
                          public, capture_root=private)
        self.assertEqual(result['plan']['plan']['controller'], 'bench ECU 44')
        self.assertEqual(result['state']['phase'], 'prepared')
        self.assertEqual(source_pack.verify(public)['status'], 'verified')
        self.assertEqual(snapshot, {str(path.relative_to(public)): p.digest(path.read_bytes())
                                   for path in public.rglob('*') if path.is_file()})
        for invalid_private in (None, public, public / 'owner-runtime'):
            with self.assertRaisesRegex(ValueError, 'outside the immutable'):
                mcp.call('diagnostic_programming_plan', {'session_name': 'owner44'},
                         public, capture_root=invalid_private)
        # An explicitly selected private legacy catalog remains supported.
        self.assertEqual(mcp.call('diagnostic_programming_plan', {'session_name': 'owner44'}, private)['state']['phase'], 'prepared')

    def test_fresh_private_ancestor_entries_and_files_are_synced_before_first_write(self):
        import os
        import stat
        private = self.root / 'fresh-runtime'
        sessions = private / 'programming-sessions'
        sessions.mkdir(parents=True)
        self.folder = sessions / 'owner44'
        directory_syncs, file_syncs = [], []
        real_fsync = os.fsync
        def observed(fd):
            path = Path(os.readlink('/proc/self/fd/' + str(fd))).resolve()
            (directory_syncs if stat.S_ISDIR(os.fstat(fd).st_mode) else file_syncs).append(path)
            return real_fsync(fd)
        with patch.object(p.os, 'fsync', side_effect=observed):
            self.prepare()
        for ancestor in (self.folder, *self.folder.parents):
            self.assertIn(ancestor, directory_syncs)
        p.simulate(self.folder)
        self.consent()
        directory_syncs.clear()
        file_syncs.clear()
        real_exchange = self.link.exchange
        first_write_checked = []
        def exchange(request):
            if unframe(request, request[1])[0] == 0x13 and not first_write_checked:
                for ancestor in (self.folder, *self.folder.parents):
                    self.assertIn(ancestor, directory_syncs)
                for name in ('backup.bin', 'target.bin', 'eeprom.bin', 'bootloader.bin',
                             'plan.json', 'state.json', 'simulation.json', 'consent.json'):
                    self.assertIn(self.folder / name, file_syncs)
                first_write_checked.append(True)
            return real_exchange(request)
        with patch.object(p.os, 'fsync', side_effect=observed), patch.object(self.link, 'exchange', side_effect=exchange):
            self.assertEqual(self.execute_op()['phase'], 'complete')
        self.assertEqual(first_write_checked, [True])

    def test_ancestor_sync_failure_prevents_hardware_and_keeps_prepared_state(self):
        import os
        self.ready()
        real_fsync = os.fsync
        def failed_parent(fd):
            if Path(os.readlink('/proc/self/fd/' + str(fd))).resolve() == self.folder.parent:
                raise OSError('Injected parent directory persistence failure')
            return real_fsync(fd)
        with patch.object(p.os, 'fsync', side_effect=failed_parent), patch.object(self.link, 'reset_bootloader', side_effect=AssertionError('hardware accessed')):
            with self.assertRaisesRegex(OSError, 'parent directory'):
                self.execute_op()
        self.assertFalse(self.link.writes)
        self.assertEqual(p.inspect(self.folder)['state']['phase'], 'prepared')

    def test_session_lock_and_atomic_journal_artifact_integrity(self):
        self.prepare()
        with p.locked(self.folder):
            with self.assertRaises(BlockingIOError):
                with p.locked(self.folder):
                    self.fail('Double attempt acquired lock')
        plan = json.loads((self.folder / 'plan.json').read_text())
        plan['plan']['controller'] = 'different'
        p.save_json(self.folder, 'plan.json', plan)
        with self.assertRaisesRegex(ValueError, 'Plan/profile'):
            p.inspect(self.folder)


class ImageTests(unittest.TestCase):
    def test_ordinary_mcp_import_does_not_require_unix_locking_or_serial(self):
        import subprocess
        import sys
        code = """
import builtins
original = builtins.__import__
def isolated(name, *args, **kwargs):
    if name in ('fcntl', 'serial'):
        raise ImportError('Unavailable platform dependency')
    return original(name, *args, **kwargs)
builtins.__import__ = isolated
from diagnostics import mcp, programming
assert mcp.TOOLS
assert programming.profile()['images']
try:
    with programming.locked('.'):
        raise AssertionError('Unexpected local write operation')
except ValueError as error:
    assert 'require Linux' in str(error)
"""
        result = subprocess.run([sys.executable, '-c', code], capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_production_rejects_generated_images(self):
        with self.assertRaises(ValueError):
            p.validate_image(b'\xff' * APP)

    def test_strict_hex_geometry_checksum_duplicate_eof(self):
        good = b':020000040000FA\n:020000000102FB\n:00000001FF\n'
        self.assertEqual(p.ihex(good)[:3], b'\x01\x02\xff')
        for bad in (good.replace(b'FB', b'FC'), good + b':00000001FF\n', good.replace(b':00000001FF\n', b''), good.replace(b':00000001FF', b':020000000102FB\n:00000001FF')):
            with self.assertRaises(ValueError):
                p.ihex(bad)


if __name__ == '__main__':
    unittest.main()
