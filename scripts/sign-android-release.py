#!/usr/bin/env python3
"""Sign release outputs with an ephemeral environment keystore and verify them."""
import argparse
import base64
import hashlib
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import zipfile


def run(*args):
    result = subprocess.run(args, check=True, capture_output=True, text=True)
    return result.stdout


def verify_native_alignment(apk):
    with zipfile.ZipFile(apk) as archive:
        libraries = [n for n in archive.namelist()
                     if re.fullmatch(r'lib/(arm64-v8a|x86_64)/[^/]+\.so', n)]
        if not libraries:
            raise ValueError('No 64-bit native libraries found')
        for name in libraries:
            data = archive.read(name)
            if data[:6] != b'\x7fELF\x02\x01':
                raise ValueError('Expected a little-endian 64-bit ELF: ' + name)
            offset = struct.unpack_from('<Q', data, 32)[0]
            size, count = struct.unpack_from('<HH', data, 54)
            for index in range(count):
                header = offset + index * size
                if struct.unpack_from('<I', data, header)[0] == 1:
                    alignment = struct.unpack_from('<Q', data, header + 48)[0]
                    if alignment < 16384:
                        raise ValueError('Native LOAD alignment below 16 KB: ' + name)


def sign(root, version):
    expected = os.environ['ANDROID_SIGNING_CERT_SHA256'].replace(':', '').lower()
    if not re.fullmatch(r'[0-9a-f]{64}', expected):
        raise ValueError('A SHA-256 signing certificate fingerprint is required')
    alias = os.environ['ANDROID_KEY_ALIAS']
    if not alias or not os.environ['ANDROID_KEYSTORE_PASSWORD']:
        raise ValueError('Signing alias and password are required')
    config = (root / 'android/app/build/generated/source/buildConfig/release/com/bluegrain/garageaid/BuildConfig.java').read_text()
    for field in ('DEFAULT_SERVER_URL', 'PREVIOUS_SERVER_URLS', 'DEFAULT_BEARER_TOKEN'):
        if not re.search(r'\b' + field + r'\s*=\s*"";', config):
            raise ValueError('Release connection defaults must be empty')
    tools = Path(os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT']) / 'build-tools/36.0.0'
    unsigned = root / 'android/app/build/outputs/apk/release/app-release-unsigned.apk'
    bundle = root / 'android/app/build/outputs/bundle/release/app-release.aab'
    metadata = run(str(tools / 'aapt2'), 'dump', 'badging', str(unsigned))
    if ('application-debuggable' in metadata
            or not re.search(r"package: name='com\.bluegrain\.garageaid'.*versionName='" + re.escape(version) + "'", metadata)):
        raise ValueError('Expected a non-debuggable GarageAid APK at the release version')
    verify_native_alignment(unsigned)
    output = root / 'artifacts/releases'
    output.mkdir(parents=True, exist_ok=True)
    apk = output / f'garageaid-{version}.apk'
    aab = output / f'garageaid-{version}.aab'
    # The key never enters the checkout, caches or uploaded artifact directory.
    with tempfile.TemporaryDirectory(prefix='garageaid-signing-', dir=os.environ.get('RUNNER_TEMP')) as temporary:
        keystore = Path(temporary) / 'release.jks'
        keystore.write_bytes(base64.b64decode(os.environ['ANDROID_KEYSTORE_BASE64'], validate=True))
        keystore.chmod(0o600)
        cert = subprocess.run(['keytool', '-exportcert', '-keystore', str(keystore),
                               '-alias', alias, '-storepass:env', 'ANDROID_KEYSTORE_PASSWORD'],
                              check=True, capture_output=True).stdout
        if hashlib.sha256(cert).hexdigest() != expected:
            raise ValueError('Keystore certificate does not match the release fingerprint')
        run(str(tools / 'apksigner'), 'sign', '--ks', str(keystore), '--ks-key-alias', alias,
            '--ks-pass', 'env:ANDROID_KEYSTORE_PASSWORD', '--v4-signing-enabled', 'false',
            '--debuggable-apk-permitted', 'false', '--out', str(apk), str(unsigned))
        verified = run(str(tools / 'apksigner'), 'verify', '--verbose', '--print-certs', str(apk))
        if (f'Signer #1 certificate SHA-256 digest: {expected}' not in verified
                or 'Number of signers: 1' not in verified):
            raise ValueError('APK signer does not match the release fingerprint')
        run(str(tools / 'zipalign'), '-c', '-P', '16', '4', str(apk))
        run('jarsigner', '-keystore', str(keystore), '-storepass:env', 'ANDROID_KEYSTORE_PASSWORD',
            '-keypass:env', 'ANDROID_KEYSTORE_PASSWORD', '-sigalg', 'SHA256withRSA',
            '-digestalg', 'SHA-256', '-signedjar', str(aab), str(bundle), alias)
        run('jarsigner', '-verify', '-strict', '-keystore', str(keystore),
            '-storepass:env', 'ANDROID_KEYSTORE_PASSWORD', str(aab))
        certificate = run('keytool', '-printcert', '-jarfile', str(aab))
        fingerprint = ':'.join(expected[i:i+2] for i in range(0, len(expected), 2)).upper()
        if 'SHA256: ' + fingerprint not in certificate:
            raise ValueError('Bundle signer does not match the release fingerprint')
    print(f'Verified signed APK/AAB, empty defaults and 16 KB alignment. Certificate SHA-256: {expected}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--version', required=True)
    args = parser.parse_args()
    if not re.fullmatch(r'\d+\.\d+\.\d+(?:-[A-Za-z0-9][A-Za-z0-9.-]*)?', args.version):
        parser.error('Invalid release version')
    sign(Path(__file__).resolve().parent.parent, args.version)
