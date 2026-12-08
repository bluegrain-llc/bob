import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


class ConfigureTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        for folder in ('scripts', 'backend', 'android'):
            (self.root / folder).mkdir()
        binary = self.root / 'bin/codex'
        binary.parent.mkdir()
        binary.write_text('#!/bin/sh\nexit 0\n')
        binary.chmod(0o755)
        self.environment = dict(os.environ, OPENAI_API_KEY='', PATH=str(binary.parent) + os.pathsep + os.environ.get('PATH', ''))
        shutil.copy(Path(__file__).with_name('configure.py'), self.root / 'scripts/configure.py')
        self.env = self.root / 'backend/.env'
        self.props = self.root / 'android/garageaid.properties'

    def configure(self, **environment):
        return subprocess.run([sys.executable, str(self.root / 'scripts/configure.py'), '--bind', '100.64.0.1',
                               '--server-url', 'https://example.test/café'], capture_output=True, text=True,
                              env=dict(self.environment, **environment))

    def test_existing_exported_credentials_paths_and_interpolation_are_preserved(self):
        token = 'fixture-token-' + 'a' * 32
        original = (f"export GARAGEAID_BEARER_TOKEN='{token}'\n"
                    'GARAGEAID_WORK_ROOT="/mnt/Owner\'s SSD/requests"\n'
                    'GARAGEAID_DB_PATH="${HOME}/history.sqlite3"\n')
        self.env.write_text(original)
        result = self.configure()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue(self.env.read_text().startswith(original))
        self.assertIn('bearerToken=' + token, self.props.read_text())
        self.assertIn('café', self.props.read_text(encoding='utf-8'))
        self.assertNotIn(token, result.stdout + result.stderr)
        self.assertEqual(self.env.stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.props.stat().st_mode & 0o777, 0o600)

    def test_empty_example_token_is_generated_once(self):
        self.env.write_text('GARAGEAID_BEARER_TOKEN=\n')
        self.assertEqual(self.configure().returncode, 0)
        first = self.props.read_text()
        token = first.split('bearerToken=', 1)[1].splitlines()[0]
        self.assertGreaterEqual(len(token), 32)
        self.assertEqual(self.configure().returncode, 0)
        self.assertEqual(self.props.read_text(), first)

    def test_serialization_failure_preserves_private_files(self):
        original = 'GARAGEAID_BEARER_TOKEN=\nOPENAI_API_KEY=\n'
        self.env.write_text(original)
        self.props.write_text('existing-settings')
        # A generated setting must be validated before any existing file is opened for writing.
        environment = dict(self.environment, OPENAI_API_KEY='invalid\nsetting')
        result = subprocess.run([sys.executable, str(self.root / 'scripts/configure.py'), '--bind', '100.64.0.1'],
                                capture_output=True, text=True, env=environment)
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.env.read_text(), original)
        self.assertEqual(self.props.read_text(), 'existing-settings')
