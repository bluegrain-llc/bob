#!/usr/bin/env python3
"""Release gate: the configured backend must support the native UI tool before APK publication."""
import json
import os
import urllib.error
import urllib.request
from android_connection import validate_defaults

OPERATIONS = {'list', 'read', 'search', 'open', 'point', 'act'}


def check(server, token, opener=urllib.request.urlopen):
    values = {'DEFAULT_SERVER_URL': server, 'DEFAULT_BEARER_TOKEN': token, 'PREVIOUS_SERVER_URLS': ''}
    validate_defaults(values)
    request = urllib.request.Request(server.rstrip('/')+'/v1/ui', headers={'Authorization': 'Bearer '+token})
    try:
        with opener(request, timeout=15) as response:
            if response.status != 200:
                raise ValueError('UI service contract did not return success')
            raw = response.read(16385)
        if len(raw) > 16384:
            raise ValueError('UI service contract is oversized')
        data = json.loads(raw)
    except (urllib.error.URLError, OSError, ValueError) as error:
        raise ValueError('Configured backend UI contract is unavailable; deploy the matching backend before publishing the app.') from None
    if (not isinstance(data, dict) or data.get('protocol') != 1 or data.get('tool') != 'app.ui'
            or not isinstance(data.get('operations'), list)
            or not all(isinstance(op, str) for op in data['operations'])
            or not OPERATIONS.issubset(data['operations'])
            or type(data.get('enabled')) is not bool or data.get('catalog') != 'native_on_demand'):
        raise ValueError('Configured backend UI contract is incompatible; deploy the matching backend before publishing the app.')
    return data


if __name__ == '__main__':
    try:
        check(os.environ.get('GARAGEAID_APP_SERVER_URL',''), os.environ.get('GARAGEAID_APP_BEARER_TOKEN',''))
    except ValueError as error:
        raise SystemExit(str(error)) from None
    print('Verified live backend UI filesystem protocol and navigation/interaction tool.')
