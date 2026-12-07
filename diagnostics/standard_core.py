"""Audit selected standard formulas without inventing vehicle applicability.

OBDb data: CC-BY-SA-4.0. python-OBD reference: GPL-2.0-or-later.
See NOTICE-Standard-Core.txt. Source code is inspected statically, never run.
"""
import argparse
import ast
from contextlib import closing
from fractions import Fraction
import hashlib
import json
import math
from pathlib import Path
import re
import sqlite3

from . import catalog, decode

REVIEW_PATH = catalog.PACKAGE / 'standard-core-reviews.json'
REVIEW = json.loads(REVIEW_PATH.read_bytes())
LIMITS = ('Selected standard Service01 formula preparation only. A standard formula is not '
          'a source-replayed vehicle-year candidate or evidence that an ECU implements the PID. '
          'Use the selected ECU support bitmap and actual reply at runtime; retain unknown and '
          'unsupported outcomes. Encoding ranges and source-null rules are not healthy limits. '
          'No physical test is required for preparation. No connection or vehicle write.')


def selection(request):
    if not isinstance(request, str) or not re.fullmatch(r'01[0-9A-Fa-f]{2}', request):
        raise ValueError('Expected one selected standard Service01 request')
    rows = [r for r in REVIEW['metrics'] if r['id'] == request.upper()]
    if len(rows) != 1:
        raise ValueError('Request is outside the selected 24-quantity plan')
    return rows[0]


class Snapshot:
    def __init__(self, root):
        if json.loads(REVIEW_PATH.read_bytes()) != REVIEW:
            raise ValueError('Standard core review changed; reload before auditing')
        self.root, self.hashes = root, {}
        folders = {'obdb': root / 'sources/SAEJ1979',
                   'python_obd': root / 'references/brendan-w--python-OBD'}
        for source, folder in folders.items():
            for name, digest in REVIEW['sources'][source]['hashes'].items():
                path = folder / name
                if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                        or path.stat().st_size > 32 * 1024 * 1024):
                    raise ValueError('Missing or invalid bounded standard core evidence')
                actual = hashlib.sha256(path.read_bytes()).hexdigest()
                if actual != digest:
                    raise ValueError('Standard core source/license integrity failure')
                self.hashes[str(path.relative_to(root))] = actual
        self.meta = json.loads((folders['obdb'] / 'provenance.json').read_bytes())
        pin = REVIEW['sources']['obdb']
        if (self.meta.get('id') != 'obdb:SAEJ1979' or self.meta.get('dataset') != 'SAEJ1979'
                or self.meta.get('commit') != pin['commit'] or self.meta.get('license') != pin['license']
                or self.meta.get('hashes') != pin['hashes']):
            raise ValueError('Standard core source metadata disagrees with review')
        self.hashes['sources/SAEJ1979/provenance.json'] = hashlib.sha256(
            (folders['obdb'] / 'provenance.json').read_bytes()).hexdigest()
        self.source = json.loads((folders['obdb'] / 'default.json').read_bytes())
        self.commands = {}
        # Read only literal OBDCommand entries for the selected requests.
        for node in ast.walk(ast.parse((folders['python_obd'] / 'obd/commands.py').read_bytes())):
            if (isinstance(node, ast.Call) and isinstance(node.func, ast.Name)
                    and node.func.id == 'OBDCommand' and len(node.args) >= 5
                    and isinstance(node.args[2], ast.Constant) and isinstance(node.args[2].value, bytes)):
                request = node.args[2].value.decode('ascii')
                if request not in {r['id'] for r in REVIEW['metrics']}:
                    continue
                if request in self.commands:
                    raise ValueError('Ambiguous standard reference command')
                self.commands[request] = {'name': ast.literal_eval(node.args[0]),
                                          'response_bytes': ast.literal_eval(node.args[3]),
                                          'decoder': ast.unparse(node.args[4]), 'line': node.lineno}

    def definition(self, row):
        match = re.fullmatch(r'/commands/(\d+)/signals/(\d+)', row['pointer'])
        if not match:
            raise ValueError('Invalid reviewed standard source pointer')
        ci, si = map(int, match.groups())
        try:
            d = catalog.definition_record(self.meta, self.source, ci, si)
        except (IndexError, KeyError, TypeError) as error:
            raise ValueError('Reviewed standard definition is unavailable') from error
        signal, request = d['signal'], d['request']
        if (request.get('cmd') != {'01': row['id'][2:]} or signal['id'] != row['signal_id']
                or signal['fmt'].get('bix', 0) != 0 or signal['fmt'].get('len') != row['byte_width'] * 8
                or signal['fmt'].get('unit') != row['expected_source_unit']
                or self.commands.get(row['id']) != row['python_command']
                or row['python_command']['response_bytes'] != row['byte_width'] + 2
                or decode.format_issue(signal)):
            raise ValueError('Selected standard layout/command differs from reviewed contract')
        with closing(sqlite3.connect((self.root / 'catalog.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
            cached = db.execute("SELECT definition FROM definitions WHERE dataset='SAEJ1979' AND json_extract(definition,'$.pointer')=?", (row['pointer'],)).fetchall()
        if len(cached) != 1 or json.loads(cached[0][0]) != d:
            raise ValueError('Compiled standard definition disagrees with retained source')
        return d


def arithmetic_probe(row, definition):
    """Compare the retained decoder to independently reviewed affine facts."""
    last = (1 << (8 * row['byte_width'])) - 1
    probes = sorted({0, 1, 127, 128, 254, 255, last // 2, last - 1, last})
    math_rule = row['reference_arithmetic']
    nulls, comparisons = [], 0
    for raw in probes:
        decoded = decode.decode_signal(definition['signal'], raw.to_bytes(row['byte_width'], 'big'))
        expected = Fraction(raw * math_rule['mul'], math_rule['div']) + math_rule['add']
        if decoded['value'] is None:
            if not row['source_issue_ids']:
                raise ValueError('Unreviewed standard source-null rule')
            nulls.append({'raw': raw, 'obdb_value': None, 'reference_arithmetic_value': float(expected)})
        else:
            if not math.isclose(decoded['value'], float(expected), rel_tol=1e-12, abs_tol=1e-12):
                raise ValueError('Standard arithmetic differs from independent reference')
            comparisons += 1
    return {'synthetic_probe_count': len(probes), 'nonnull_arithmetic_matches': comparisons,
            'source_null_alternatives': nulls, 'physical_test': False}


def provenance(row, definition):
    return {'obdb': dict(definition['provenance'], pointer=row['pointer'],
                         source_sha256=definition['source_sha256']),
            'python_obd': {'repository': REVIEW['sources']['python_obd']['repository'],
                           'commit': REVIEW['sources']['python_obd']['commit'],
                           'url': 'https://github.com/brendan-w/python-OBD/blob/' + REVIEW['sources']['python_obd']['commit'] + '/obd/commands.py#L' + str(row['python_command']['line']),
                           'license': 'GPL-2.0-or-later', 'hashes': REVIEW['sources']['python_obd']['hashes']},
            'review_file': REVIEW_PATH.name, 'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest()}


def audit(root):
    snapshot = Snapshot(root)
    rows = []
    for row in REVIEW['metrics']:
        definition = snapshot.definition(row)
        rows.append({'request': row['id'], 'label': row['name'], 'signal_id': row['signal_id'],
                     'key': 'standard-core:' + row['id'], 'unit': row['expected_source_unit'],
                     'source_pointer': row['pointer'], 'signal': definition['signal'],
                     'source_issue_ids': row['source_issue_ids'],
                     'preparation_status': 'needs_source_review' if row['source_issue_ids'] else 'prepared_formula_conditional_on_ECU_support',
                     'cross_source_arithmetic': arithmetic_probe(row, definition),
                     'vehicle_support_status': 'unknown_until_selected_ECU_support_and_reply',
                     'source_template_addresses_are_vehicle_binding': False,
                     'physical_validation_required': False, 'healthy_reference': None,
                     'provenance': provenance(row, definition)})
    return rows, snapshot.hashes


def records(root):
    if not (root / 'sources/SAEJ1979').exists() or not (root / 'references/brendan-w--python-OBD').exists():
        return
    rows, _ = audit(root)
    for row in rows:
        yield {'kind': 'standard_core_metric_reference', 'scope': 'selected standard emissions formulas',
               'key': row['key'], 'definition': row, 'provenance': row['provenance'], 'vehicle_verified': False}
    for issue in REVIEW['issues']:
        row = next(r for r in rows if r['request'] == issue['request'])
        yield {'kind': 'standard_core_source_issue', 'scope': 'selected standard emissions formulas',
               'key': issue['id'], 'definition': issue, 'provenance': row['provenance'], 'vehicle_verified': False}


def inspect(root, request, application_response):
    row = selection(request)
    snapshot = Snapshot(root)
    d = snapshot.definition(row)
    if (not isinstance(application_response, str) or not 2 <= len(application_response) <= 1024
            or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}\s*)+', application_response)):
        raise ValueError('Expected bounded application bytes without transport framing')
    raw = bytes.fromhex(application_response)
    result = {'request': row['id'], 'source_issue_ids': row['source_issue_ids'],
              'application_response_hex': raw.hex().upper(), 'value': None,
              'unit': row['expected_source_unit'], 'source': provenance(row, d),
              'vehicle_support_status': 'unknown_supplied_reply_only',
              'vehicle_verified': False, 'healthy_assessment': None,
              'live_vehicle_connection': False, 'limits': LIMITS}
    if raw[:1] == b'\x7f':
        if len(raw) != 3 or raw[1] != 1:
            raise ValueError('Malformed/mismatched standard negative response')
        return dict(result, status='negative_response', negative_response_code=f'{raw[2]:02X}')
    if not raw.startswith(bytes.fromhex('41' + row['id'][2:])):
        raise ValueError('Positive response service/PID differs from selection')
    return interpret_quantity(snapshot, row, d, raw[2:], result)


def interpret_quantity(snapshot, row, definition, data, result):
    """Apply reviewed arithmetic after the caller validates its service context.

    Service02 callers retain their real 42/PID/frame prefix; they never forge a
    Service01 response to get a quantity decoded.
    """
    ci = int(row['pointer'].split('/')[2])
    maximum = max((s.get('fmt', {}).get('bix', 0) + s.get('fmt', {}).get('len', 0) + 7) // 8
                  for s in snapshot.source['commands'][ci]['signals'])
    if not row['byte_width'] <= len(data) <= maximum:
        raise ValueError('Truncated or excess source quantity bytes')
    decoded = decode.decode_signal(definition['signal'], data)
    result.update({k: decoded[k] for k in ('raw', 'value', 'status')})
    result['remaining_data_hex'] = data[row['byte_width']:].hex().upper()
    if row['source_issue_ids']:
        result['source_review_required'] = True
        result['source_issues'] = [i for i in REVIEW['issues'] if i['id'] in row['source_issue_ids']]
        rule = row['reference_arithmetic']
        result['reference_arithmetic_alternative'] = float(Fraction(decoded['raw'] * rule['mul'], rule['div']) + rule['add'])
        result['alternative_is_selected_value'] = False
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument('operation', choices=['audit', 'decode'])
    parser.add_argument('--request')
    parser.add_argument('--application-response')
    args = parser.parse_args()
    output = audit(args.root)[0] if args.operation == 'audit' else inspect(args.root, args.request, args.application_response)
    print(json.dumps(output, indent=2, allow_nan=False))
