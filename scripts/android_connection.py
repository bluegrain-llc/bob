"""Validate baked-in Android connection defaults without printing credentials."""
import argparse
import ipaddress
import json
import os
from pathlib import Path
import re
from urllib.parse import urlsplit


FIELDS = {
    'DEFAULT_SERVER_URL': 'GARAGEAID_APP_SERVER_URL',
    'DEFAULT_BEARER_TOKEN': 'GARAGEAID_APP_BEARER_TOKEN',
    'PREVIOUS_SERVER_URLS': 'GARAGEAID_APP_PREVIOUS_SERVER_URLS',
}


def validate_url(value):
    try:
        url = urlsplit(value)
        host = url.hostname
        port = url.port
        valid = (value and not any(c.isspace() or ord(c) < 32 for c in value)
                 and url.scheme in ('http', 'https') and host
                 and not url.username and not url.password and '?' not in value and '#' not in value
                 and (port is None or 1 <= port <= 65535))
        if url.scheme == 'http' and host != 'localhost':
            address = ipaddress.ip_address(host)
            valid = valid and (str(address) in ('127.0.0.1', '::1') or (
                address.version == 4 and address in ipaddress.ip_network('100.64.0.0/10')))
    except ValueError:
        valid = False
    if not valid:
        raise ValueError('App server URL must use HTTPS or Tailscale/loopback HTTP, without credentials, query or fragment')


def validate_defaults(values):
    validate_url(values['DEFAULT_SERVER_URL'])
    token = values['DEFAULT_BEARER_TOKEN']
    if len(token) < 32 or any(c.isspace() or ord(c) < 32 or ord(c) > 126 for c in token):
        raise ValueError('App bearer token must contain at least 32 printable non-whitespace ASCII characters')
    for alias in values['PREVIOUS_SERVER_URLS'].split(','):
        if alias.strip():
            validate_url(alias.strip())


def verify_build(root, variant):
    config = (root / f'android/app/build/generated/source/buildConfig/{variant}/com/bluegrain/garageaid/BuildConfig.java').read_text()
    values = {}
    for field, environment in FIELDS.items():
        match = re.search(r'\b' + field + r'\s*=\s*("(?:[^"\\]|\\.)*");', config)
        if not match:
            raise ValueError('Missing Android connection field: ' + field)
        values[field] = json.loads(match.group(1))
        if environment in os.environ and values[field] != os.environ[environment]:
            raise ValueError('Android connection default does not match ' + environment)
    validate_defaults(values)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--variant', choices=('debug', 'release'))
    args = parser.parse_args()
    if args.variant:
        verify_build(Path(__file__).resolve().parent.parent, args.variant)
    else:
        validate_defaults({field: os.environ.get(environment, '') for field, environment in FIELDS.items()})
    print('Verified preconfigured Android server access.')
