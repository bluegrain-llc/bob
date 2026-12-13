import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import release


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        config = self.root / 'android/app/build.gradle.kts'
        config.parent.mkdir(parents=True)
        config.write_text('versionName = "0.8.1"\nversionCode = 25\n')
        self.assets = self.root / 'artifacts/releases'
        self.assets.mkdir(parents=True)
        names = ['garageaid-0.8.1.apk', 'garageaid-0.8.1.aab',
                 'garageaid-obd-montero-traverse-0.8.1-linux-x86_64.tar.gz']
        lines = []
        for name in names:
            data = name.encode()
            (self.assets / name).write_bytes(data)
            lines.append(hashlib.sha256(data).hexdigest() + '  ./' + name)
        (self.assets / 'SHA256SUMS').write_text('\n'.join(lines) + '\n')
        self.commit = 'a' * 40

    def test_release_check_gate_waits_for_success_in_this_attempt(self):
        replies = [[{'jobs': []}], [{'jobs': [
            {'name': 'Release checks passed', 'status': 'queued', 'conclusion': None},
        ]}], [{'jobs': []}, {'jobs': [
            {'name': 'Release checks passed', 'status': 'completed', 'conclusion': 'success'},
        ]}]]
        with patch.object(release, 'run', side_effect=map(json.dumps, replies)) as api, \
             patch.object(release.time, 'sleep') as sleep:
            release.wait_for_checks('bluegrain-llc/bob', 123, 2)
        self.assertEqual(2, sleep.call_count)
        self.assertEqual(3, api.call_count)
        api.assert_called_with('gh', 'api', '--paginate', '--slurp',
                               'repos/bluegrain-llc/bob/actions/runs/123/attempts/2/jobs?per_page=100')

    def test_failed_or_skipped_release_check_gate_blocks_signing(self):
        for conclusion in ('failure', 'cancelled', 'skipped'):
            jobs = [{'name': 'Release checks passed', 'status': 'completed', 'conclusion': conclusion}]
            with self.subTest(conclusion=conclusion), \
                 patch.object(release, 'run', return_value=json.dumps([{'jobs': jobs}])), \
                 self.assertRaisesRegex(ValueError, 'Release checks did not pass'):
                release.wait_for_checks('bluegrain-llc/bob', 123, 2)

    def test_absent_release_check_gate_times_out(self):
        with patch.object(release, 'run', return_value=json.dumps([{'jobs': []}])), \
             patch.object(release.time, 'monotonic', side_effect=[0, 0, 1, 1]), \
             patch.object(release.time, 'sleep'), \
             self.assertRaisesRegex(TimeoutError, 'required release checks'):
            release.wait_for_checks('bluegrain-llc/bob', 123, 2, wait_seconds=1)

    def test_only_matching_tag_can_publish(self):
        self.assertEqual('true', release.metadata(self.root, 'refs/tags/v0.8.1')['publish'])
        for ref in ('refs/heads/main', 'refs/heads/v0.8.1', 'refs/tags/v0.8.0',
                    'refs/tags/v0.8.1;echo-bad'):
            with self.subTest(ref=ref), self.assertRaises(ValueError):
                release.metadata(self.root, ref)

    def test_main_dry_run_never_publishes_and_other_branches_are_rejected(self):
        self.assertEqual('false', release.metadata(self.root, 'refs/heads/main', True)['publish'])
        self.assertEqual('false', release.metadata(self.root, 'refs/tags/v0.8.1', True)['publish'])
        with self.assertRaises(ValueError):
            release.metadata(self.root, 'refs/heads/feature', True)

    def test_corrupted_and_missing_downloads_are_rejected(self):
        self.assertEqual(4, len(release.checked_assets(self.assets, '0.8.1')))
        apk = self.assets / 'garageaid-0.8.1.apk'
        apk.write_bytes(b'corrupted')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            release.checked_assets(self.assets, '0.8.1')
        apk.unlink()
        with self.assertRaises(FileNotFoundError):
            release.checked_assets(self.assets, '0.8.1')

    def test_extra_files_cannot_be_accidentally_published(self):
        (self.assets / 'release.jks').write_bytes(b'private')
        with self.assertRaisesRegex(ValueError, 'exactly'):
            release.checked_assets(self.assets, '0.8.1')

    def test_duplicate_and_traversal_checksum_entries_are_rejected(self):
        manifest = self.assets / 'SHA256SUMS'
        original = manifest.read_text()
        for extra in (original.splitlines()[0], '0' * 64 + '  ../outside'):
            manifest.write_text(original + extra + '\n')
            with self.subTest(extra=extra), self.assertRaises(ValueError):
                release.checked_assets(self.assets, '0.8.1')

    def fake_github(self, existing=None, bad_digest=False, failed_upload=False,
                    moved_tag=False, moved_during_upload=False):
        tag_reads = 0
        created = False

        def command(*args):
            nonlocal tag_reads, created
            if args[:3] == ('gh', 'repo', 'view'):
                return json.dumps({'nameWithOwner': 'bluegrain-llc/bob'})
            if args[:3] == ('gh', 'api', 'repos/bluegrain-llc/bob/commits/v0.8.1'):
                tag_reads += 1
                changed = moved_tag or (moved_during_upload and tag_reads > 1)
                return ('b' * 40 if changed else self.commit) + '\n'
            if '--paginate' in args:
                draft = existing or ({'tag_name': 'v0.8.1', 'draft': True,
                                      'target_commitish': self.commit} if created else None)
                return json.dumps([[dict(draft, id=123)] if draft else []])
            if args[:3] == ('gh', 'release', 'create'):
                created = True
            if args[:3] == ('gh', 'release', 'upload') and failed_upload:
                raise subprocess.CalledProcessError(1, args)
            if args[:3] == ('gh', 'api', 'repos/bluegrain-llc/bob/releases/tags/v0.8.1'):
                raise subprocess.CalledProcessError(1, args, stderr='Not Found (HTTP 404)')
            if args[:3] == ('gh', 'api', 'repos/bluegrain-llc/bob/releases/123'):
                hashes = release.checked_assets(self.assets, '0.8.1')
                if bad_digest:
                    hashes['garageaid-0.8.1.apk'] = 'sha256:' + '0' * 64
                return json.dumps({'assets': [{'name': name, 'digest': digest}
                                             for name, digest in hashes.items()],
                                   'draft': True, 'target_commitish': self.commit,
                                   'html_url': 'https://example.test/release'})
            return ''
        return patch.object(release, 'run', side_effect=command)

    def assert_not_published(self, commands):
        self.assertFalse(any(call.args[:3] == ('gh', 'release', 'edit')
                             for call in commands.call_args_list))

    def test_publish_waits_for_complete_verified_upload(self):
        with self.fake_github() as commands:
            release.publish(self.root, 'v0.8.1', self.commit)
        mutations = [call.args for call in commands.call_args_list if call.args[:2] == ('gh', 'release')]
        self.assertEqual(['create', 'upload', 'edit'], [args[2] for args in mutations])
        self.assertIn('--draft', mutations[0])
        self.assertIn('--draft=false', mutations[-1])
        self.assertTrue(any(call.args[:3] == ('gh', 'api', 'repos/bluegrain-llc/bob/releases/123')
                            for call in commands.call_args_list))

    def test_upload_failure_or_digest_mismatch_leaves_draft(self):
        for arguments in ({'failed_upload': True}, {'bad_digest': True}):
            with self.subTest(arguments=arguments), self.fake_github(**arguments) as commands:
                with self.assertRaises((ValueError, subprocess.CalledProcessError)):
                    release.publish(self.root, 'v0.8.1', self.commit)
                self.assert_not_published(commands)

    def test_published_releases_and_other_commit_drafts_are_preserved(self):
        for existing in ({'tag_name': 'v0.8.1', 'draft': False, 'target_commitish': self.commit},
                         {'tag_name': 'v0.8.1', 'draft': True, 'target_commitish': 'b' * 40}):
            with self.subTest(existing=existing), self.fake_github(existing=existing) as commands:
                with self.assertRaises(ValueError):
                    release.publish(self.root, 'v0.8.1', self.commit)
                self.assertFalse(any(call.args[:2] == ('gh', 'release')
                                     for call in commands.call_args_list))

    def test_matching_draft_can_resume_after_failure(self):
        existing = {'tag_name': 'v0.8.1', 'draft': True, 'target_commitish': self.commit}
        with self.fake_github(existing=existing) as commands:
            release.publish(self.root, 'v0.8.1', self.commit)
        self.assertFalse(any(call.args[:3] == ('gh', 'release', 'create')
                             for call in commands.call_args_list))
        self.assertTrue(any(call.args[:3] == ('gh', 'release', 'edit')
                            for call in commands.call_args_list))

    def test_moved_tag_prevents_all_release_mutations(self):
        with self.fake_github(moved_tag=True) as commands:
            with self.assertRaisesRegex(ValueError, 'tag moved'):
                release.publish(self.root, 'v0.8.1', self.commit)
        self.assertFalse(any(call.args[:2] == ('gh', 'release')
                             for call in commands.call_args_list))

    def test_tag_moved_during_upload_leaves_draft(self):
        with self.fake_github(moved_during_upload=True) as commands:
            with self.assertRaisesRegex(ValueError, 'tag moved during upload'):
                release.publish(self.root, 'v0.8.1', self.commit)
        self.assert_not_published(commands)


if __name__ == '__main__':
    unittest.main()
