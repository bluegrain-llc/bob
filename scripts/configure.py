#!/usr/bin/env python3
"""Generate a private bearer token and baked-in APK connection defaults. Never prints secrets."""
import argparse
import ipaddress
import os
from pathlib import Path
import secrets
import re
import tempfile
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
# Keep existing dotenv expressions and quoting intact; dotenvy expands them at
# startup. Only generated or deliberately changed settings are rewritten.
entry = re.compile(r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$")
lines = env.read_text(encoding='utf-8').splitlines() if env.exists() else []
values, raw_values = {}, {}
for line in lines:
    match = entry.match(line)
    if match and match[1] not in values:
        key, raw = match.groups()
        parsed = shlex.split(raw, comments=True)
        values[key] = parsed[0] if parsed else ''
        raw_values[key] = raw
aliases_to_add = {}
for key, value in list(values.items()):
    replacement = 'GARAGEAID_' + key[4:]
    if key.startswith('BOB_') and replacement not in values:
        values[replacement] = value
        aliases_to_add[replacement] = raw_values[key]
updates = {}
if not values.get('GARAGEAID_BEARER_TOKEN'):
    updates['GARAGEAID_BEARER_TOKEN'] = secrets.token_urlsafe(36)
if not values.get('OPENAI_API_KEY'):
    updates['OPENAI_API_KEY'] = os.getenv('OPENAI_API_KEY', '')
updates['GARAGEAID_BIND'] = f'{address}:{args.port}'
updates['GARAGEAID_CODEX_BIN'] = subprocess.check_output(['which', 'codex'], text=True).strip()
values.update(updates)

def quoted(value):
    assert '\n' not in value and '\r' not in value, 'Settings must fit on one line'
    return '"' + value.replace('\\', '\\\\').replace('"', '\\"').replace('$', '\\$') + '"'

# Validate and serialize everything before replacing either private file.
env_lines = [line for line in lines if not ((match := entry.match(line)) and match[1] in updates)]
env_lines += [f'{key}={raw}' for key, raw in aliases_to_add.items() if key not in updates]
env_lines += [f'{key}={quoted(value)}' for key, value in updates.items()]
env_text = '\n'.join(env_lines) + '\n'
props_text = f'serverUrl={endpoint}\nbearerToken={values["GARAGEAID_BEARER_TOKEN"]}\n'
if aliases:
    props_text += 'previousServerUrls=' + ','.join(aliases) + '\n'

def save_private(path, text):
    with tempfile.NamedTemporaryFile(mode='w', encoding='utf-8', dir=path.parent, delete=False) as output:
        temporary = Path(output.name)
        try:
            os.fchmod(output.fileno(), 0o600)
            output.write(text)
            output.flush()
            os.fsync(output.fileno())
            os.replace(temporary, path)
        finally:
            temporary.unlink(missing_ok=True)

save_private(env, env_text)
save_private(props, props_text)
print(f'Configured GarageAid for {endpoint}. Secret files have mode 0600.')
print('Local transcription needs no OpenAI key. Set OPENAI_API_KEY in backend/.env only for cloud transcription.' if not values.get('OPENAI_API_KEY') else 'An OpenAI key is configured for optional cloud transcription; its validity has not been checked.')
