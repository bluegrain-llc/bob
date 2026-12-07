"""Interpret a supplied ELM PPS report without configuring an adapter."""
import hashlib
import json
import re

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'elm-parameter-reviews.json'
REVIEW = json.loads(REVIEW_PATH.read_bytes())
LIMITS = ('PPS reports stored values and enable flags, including unsupported parameter slots. '
          'Presence, OK replies and version strings do not prove implemented commands, electrical '
          'interfaces, live timing, vehicle/module fitment or programming support. Type D values '
          'take effect after defaults are restored; no restoration or parameter write is performed.')


def audit(root):
    if json.loads(REVIEW_PATH.read_bytes()) != REVIEW:
        raise ValueError('ELM parameter review changed; reload before source verification')
    source = REVIEW['source']
    path = root / source['path']
    if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
            or path.stat().st_size > 2 * 1024 * 1024
            or hashlib.sha256(path.read_bytes()).hexdigest() != source['sha256']):
        raise ValueError('ELM parameter source integrity failure')
    return dict(source, review_sha256=hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest())


def records(root):
    if not (root / REVIEW['source']['path']).exists():
        return
    provenance = audit(root)
    for row in REVIEW['parameters']:
        yield {'kind': 'adapter_parameter_reference', 'scope': 'ELM327DSL protocol 5',
               'key': 'ELM327DSL-PP' + row['id'],
               'definition': dict(row, does_not_establish_adapter_support=True, auto_execute=False),
               'provenance': dict(provenance, page=75), 'vehicle_verified': False}
    yield {'kind': 'adapter_parameter_reference', 'scope': 'ELM327 PPS report format',
           'key': 'ELM327DSL-PPS-report', 'definition': REVIEW['report_format'],
           'provenance': dict(provenance, page=71), 'vehicle_verified': False}


def parse_snapshot(text, version_claim=None):
    if (not isinstance(text, str) or not 1 <= len(text) <= 4096
            or not text.isascii() or any(ord(c) < 32 and c not in '\r\n\t' for c in text)):
        raise ValueError('Expected bounded ASCII PPS reply')
    if version_claim is not None and (not isinstance(version_claim, str) or not 1 <= len(version_claim) <= 128
                                      or any(ord(c) < 32 or ord(c) == 127 for c in version_claim)):
        raise ValueError('Expected bounded supplied version label')
    # Exactly one terminal prompt may be included. A second report after a
    # prompt is a different observation and must not be combined here.
    if '>' in text:
        body, tail = text.split('>', 1)
        if tail.strip():
            raise ValueError('Unexpected bytes after PPS prompt')
        text = body
    lines = [line.strip().upper() for line in text.replace('\r', '\n').splitlines() if line.strip()]
    if lines and re.fullmatch(r'AT\s*PPS', lines[0]):
        lines = lines[1:]
    result = {'status': 'reported_parameter_snapshot', 'version_claim': version_claim,
              'reported_parameters': [], 'fast_init_reference_comparison': [],
              'source_revision': REVIEW['source']['revision'],
              'source_evidence_verified_here': False, 'observation_origin': 'supplied_unverified',
              'physical_adapter_verified': False, 'command_support_established': False,
              'active_timing_established': False, 'live_vehicle_connection': False,
              'limits': LIMITS}
    if lines == ['?']:
        return dict(result, status='PPS_query_reported_unsupported', report_entry_count=0,
                    complete_00_through_2F_report=False)
    entries = {}
    for line in lines:
        matches = list(re.finditer(r'([0-9A-F]{2}):([0-9A-F]{2})\s+([NF])', line))
        cursor = 0
        if not matches:
            raise ValueError('Malformed PPS report row')
        for match in matches:
            if line[cursor:match.start()].strip() or (cursor and match.start() == cursor):
                raise ValueError('Unexpected PPS report text')
            identifier, value, state = match.groups()
            if int(identifier, 16) > 0x2F or identifier in entries:
                raise ValueError('Duplicate or unreviewed PPS slot')
            entries[identifier] = {'id': identifier, 'stored_hex': value, 'reported_enabled': state == 'N'}
            cursor = match.end()
        if line[cursor:].strip():
            raise ValueError('Unexpected PPS report suffix')
    if not entries:
        raise ValueError('Empty PPS report')
    result['reported_parameters'] = [entries[k] for k in sorted(entries)]
    result['report_entry_count'] = len(entries)
    result['complete_00_through_2F_report'] = len(entries) == 48
    for row in REVIEW['parameters']:
        entry = entries.get(row['id'])
        result['fast_init_reference_comparison'].append({
            'id': row['id'], 'name': row['name'], 'reference': 'ELM327DSL-PP' + row['id'],
            'report_status': 'reported' if entry is not None else 'missing',
            'stored_hex': entry['stored_hex'] if entry else None,
            'reported_enabled': entry['reported_enabled'] if entry else None,
            'stored_candidate_ms': int(entry['stored_hex'], 16) * row['milliseconds_per_count']
                                   if entry and entry['reported_enabled'] else None,
            'source_factory_reference_ms': row['factory_value'] * row['milliseconds_per_count'],
            'candidate_is_active_timing': False, 'change_effect': row['change_effect']})
    return result


def inspect(root, **arguments):
    source = audit(root)
    return dict(parse_snapshot(**arguments), source=source, source_evidence_verified_here=True)


def preview(text, version_claim=None):
    result = parse_snapshot(text, version_claim)
    result.pop('reported_parameters')
    result['decoder_sha256'] = hashlib.sha256(catalog.PACKAGE.joinpath('elm_parameters.py').read_bytes()).hexdigest()
    return result
