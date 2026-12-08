#!/usr/bin/env python3
"""Generate a private bearer token and baked-in APK connection defaults. Never prints secrets."""
import argparse
import ipaddress
import os
from pathlib import Path
import secrets
import shlex
import subprocess
from urllib.parse import urlsplit

parser = argparse.ArgumentParser()
parser.add_argument('--bind', help='Tailscale IPv4, without a port; auto-detected by default')
parser.add_argument('--port', type=int, default=18787)
parser.add_argument('--server-url', help='Phone-facing HTTPS base URL, including an optional path; preserves the existing URL when omitted')
args = parser.parse_args()
root = Path(__file__).resolve().parents[1]
address = args.bind or subprocess.check_output(['tailscale', 'ip', '-4'], text=True).strip().splitlines()[0]
assert 1 <= args.port <= 65535
address = str(ipaddress.IPv4Address(address))
assert ipaddress.IPv4Address(address) in ipaddress.IPv4Network('100.64.0.0/10'), 'Use the Linux Tailscale IPv4'
props = root / 'android' / 'garageaid.properties'
source_props = props if props.exists() else root / 'android' / 'bob.properties'
previous_props = {}
if source_props.exists():
    for line in source_props.read_text().splitlines():
        if '=' in line and not line.startswith('#'):
            key, value = line.split('=', 1)
            previous_props[key] = value
endpoint = args.server_url or previous_props.get('serverUrl') or f'http://{address}:{args.port}'
endpoint = endpoint.strip().rstrip('/')
url = urlsplit(endpoint)
assert url.scheme in ('http', 'https') and url.hostname and not url.username and not url.password and not url.query and not url.fragment and '?' not in endpoint and '#' not in endpoint, 'Use an HTTP(S) base URL without credentials, query or fragment'
assert '\n' not in endpoint and '\r' not in endpoint
if url.scheme == 'http':
    try:
        host = ipaddress.ip_address(url.hostname)
        assert host.is_loopback or (host.version == 4 and host in ipaddress.IPv4Network('100.64.0.0/10')), 'Use HTTPS outside Tailscale/loopback'
    except ValueError:
        assert url.hostname == 'localhost', 'Use HTTPS outside Tailscale/loopback'
aliases = [value for value in previous_props.get('previousServerUrls', '').split(',') if value]
old_endpoint = previous_props.get('serverUrl')
if args.server_url and old_endpoint and old_endpoint != endpoint and old_endpoint not in aliases:
    aliases.append(old_endpoint)
env = root / 'backend' / '.env'
values = {}
if env.exists():
    for line in env.read_text().splitlines():
        if '=' in line and not line.startswith('#'):
            key, raw = line.split('=', 1)
            parsed = shlex.split(raw, comments=True)
            values[key] = parsed[0] if parsed else ''
# Preserve existing credentials and choices when adopting the new names.
for key, value in list(values.items()):
    if key.startswith('BOB_'):
        values.setdefault('GARAGEAID_' + key[4:], value)
values.setdefault('GARAGEAID_BEARER_TOKEN', secrets.token_urlsafe(36))
if not values.get('OPENAI_API_KEY'):
    values['OPENAI_API_KEY'] = os.getenv('OPENAI_API_KEY', '')
values['GARAGEAID_BIND'] = f'{address}:{args.port}'
values['GARAGEAID_CODEX_BIN'] = subprocess.check_output(['which', 'codex'], text=True).strip()
# dotenv single-quoted values avoid expansion and keep spaces in paths.
with env.open('w') as output:
    os.chmod(env, 0o600)
    for key, value in values.items():
        assert '\n' not in value and "'" not in value
        output.write(f"{key}='{value.strip(chr(39))}'\n")
with props.open('w') as output:
    os.chmod(props, 0o600)
    output.write(f'serverUrl={endpoint}\nbearerToken={values["GARAGEAID_BEARER_TOKEN"].strip(chr(39))}\n')
    if aliases:
        output.write('previousServerUrls=' + ','.join(aliases) + '\n')
print(f'Configured GarageAid for {endpoint}. Secret files have mode 0600.')
print('Local transcription needs no OpenAI key. Set OPENAI_API_KEY in backend/.env only for cloud transcription.' if not values.get('OPENAI_API_KEY') else 'An OpenAI key is configured for optional cloud transcription; its validity has not been checked.')
