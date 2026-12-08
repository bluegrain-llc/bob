import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from android_connection import FIELDS, validate_defaults, verify_build


class AndroidConnectionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.config = self.root / 'android/app/build/generated/source/buildConfig/release/com/bluegrain/garageaid/BuildConfig.java'
        self.config.parent.mkdir(parents=True)
        self.values = {
            'DEFAULT_SERVER_URL': 'https://garage.example/garageaid',
            'DEFAULT_BEARER_TOKEN': 'fixture-token-' + 'a' * 32,
            'PREVIOUS_SERVER_URLS': 'http://100.64.0.1:18787,http://127.0.0.1:18790',
        }
        self.environment = patch.dict(os.environ, {}, clear=True)
        self.environment.start()
        self.addCleanup(self.environment.stop)

    def write_config(self):
        self.config.write_text('\n'.join(f'public static final String {field} = {json.dumps(value)};'
                                         for field, value in self.values.items()))

    def test_configured_release_accepts_local_defaults_and_environment_matches(self):
        self.write_config()
        verify_build(self.root, 'release')
        with patch.dict(os.environ, {env: self.values[field] for field, env in FIELDS.items()}):
            verify_build(self.root, 'release')

    def test_empty_or_partial_release_defaults_are_rejected(self):
        for field in ('DEFAULT_SERVER_URL', 'DEFAULT_BEARER_TOKEN'):
            with self.subTest(field=field):
                original = self.values[field]
                self.values[field] = ''
                self.write_config()
                with self.assertRaises(ValueError):
                    verify_build(self.root, 'release')
                self.values[field] = original

    def test_stale_build_or_override_cannot_be_signed(self):
        self.write_config()
        for field, env in FIELDS.items():
            with self.subTest(field=field), patch.dict(os.environ, {env: 'different-deployment-value'}):
                with self.assertRaisesRegex(ValueError, 'does not match') as error:
                    verify_build(self.root, 'release')
                self.assertNotIn('different-deployment-value', str(error.exception))
                self.assertNotIn(self.values['DEFAULT_BEARER_TOKEN'], str(error.exception))

    def test_invalid_urls_and_header_values_are_rejected_without_echoing_secrets(self):
        for url in ('', 'http://example.com', 'https://user:password@example.com',
                    'https://example.com?', 'https://example.com#', 'https://example.com:70000',
                    'https://example.com/\npath', 'not-a-url'):
            with self.subTest(url=url), self.assertRaises(ValueError):
                validate_defaults(dict(self.values, DEFAULT_SERVER_URL=url))
        for token in ('too-short', 'a' * 32 + '\nInjected: header', 'a' * 32 + ' ', 'a' * 32 + 'é'):
            with self.subTest(token=token), self.assertRaises(ValueError) as error:
                validate_defaults(dict(self.values, DEFAULT_BEARER_TOKEN=token))
            self.assertNotIn(token, str(error.exception))

    def test_escaped_token_round_trips_and_missing_field_is_rejected(self):
        self.values['DEFAULT_BEARER_TOKEN'] += '"\\'
        self.write_config()
        verify_build(self.root, 'release')
        self.config.write_text(self.config.read_text().replace('DEFAULT_BEARER_TOKEN', 'WRONG_FIELD'))
        with self.assertRaisesRegex(ValueError, 'Missing Android connection field'):
            verify_build(self.root, 'release')


if __name__ == '__main__':
    unittest.main()
