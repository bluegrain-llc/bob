"""Interpret supplied classic OBD faults and freeze frames, per response.

Independent protocol facts, not upstream scanner execution. See
emission-fault-reviews.json and NOTICE-CAN-Monitor-Sources.txt.
"""
import hashlib
import json
from pathlib import Path
import re

from . import catalog, decode, elm, standard_core

REVIEW_PATH = catalog.PACKAGE / 'emission-fault-reviews.json'
SERVICES = {3: 'stored', 7: 'pending', 10: 'permanent'}
BITMAPS = tuple(range(0, 256, 32))
LIMITS = ('Supplied classic OBD emissions observations only. Each reply/ECU remains separate; '
          'legacy replies are fragments without a total count or sequence/completeness proof. '
          'No data or a negative response is not a zero-fault report. NRC78 is response pending. '
          'Codes identify reported faults, not failed parts or repairs. No UDS three-byte DTC, '
          'ABS/SRS coverage, healthy verdict, vehicle identity, connection, clearing or writes.')


def review():
    return json.loads(REVIEW_PATH.read_bytes())


def audit(root):
    r = review()
    hashes = {}
    for name, digest in r['source_sha256'].items():
        path = root / name
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 10 * 1024 * 1024):
            raise ValueError('Missing or invalid bounded emission-fault evidence')
        actual = hashlib.sha256(path.read_bytes()).hexdigest()
        if actual != digest:
            raise ValueError('Emission-fault source/license integrity failure')
        hashes[name] = actual
    return hashes


def provenance():
    r = review()
    return {'review_file': REVIEW_PATH.name,
            'review_sha256': hashlib.sha256(REVIEW_PATH.read_bytes()).hexdigest(),
            'sources': r['sources'], 'source_sha256': r['source_sha256'],
            'original_evidence_rechecked_by_this_decode': False}


def records(root):
    r = review()
    if not all((root / name).exists() for name in r['source_sha256']):
        return
    audit(root)
    for entry in r['references']:
        yield {'kind': 'emissions_fault_layout_reference', 'scope': 'classic standard OBD emissions',
               'key': entry['key'], 'definition': entry, 'provenance': provenance(),
               'vehicle_verified': False}


def validate(protocol, request):
    if type(protocol) is not int or not 1 <= protocol <= 9:
        raise ValueError('Expected classic ELM protocol 1..9')
    raw = elm.request_bytes(request)
    if raw[0] not in (*SERVICES, 2):
        raise ValueError('Expected read-only Service03/07/0A or one Service02 PID/frame')
    return raw


def application(payload):
    if not isinstance(payload, str) or not re.fullmatch(r'(?:[0-9A-Fa-f]{2}){1,4095}', payload):
        raise ValueError('Expected bounded application hex without headers, PCI or checksum')
    return bytes.fromhex(payload)


def common(data, protocol, request):
    return {'payload': data.hex().upper(), 'protocol': protocol,
            'request': request.hex().upper(), 'vehicle_verified': False,
            'healthy_assessment': None, 'live_vehicle_connection': False,
            'layout_source': provenance(), 'limits': LIMITS}


def negative(data, service, result):
    if data[0] != 0x7F:
        return None
    if len(data) != 3 or data[1] != service:
        raise ValueError('Malformed or mismatched negative response')
    return dict(result, status='response_pending' if data[2] == 0x78 else 'negative_response',
                negative_response_code=f'{data[2]:02X}', support_conclusion='unknown')


def decode_dtcs(payload, protocol, request):
    requested = validate(protocol, request)
    if requested[0] not in SERVICES:
        raise ValueError('Expected Service03/07/0A')
    data = application(payload)
    result = dict(common(data, protocol, requested), fault_category=SERVICES[requested[0]])
    nr = negative(data, requested[0], result)
    if nr is not None:
        return nr
    if data[0] != requested[0] + 0x40:
        raise ValueError('Positive DTC service differs from request')
    if protocol in elm.CAN_PROTOCOLS:
        if len(data) < 2 or len(data) != 2 + data[1] * 2:
            raise ValueError('CAN DTC count/length disagrees; excess application bytes are not padding')
        count, body, layout = data[1], data[2:], 'CAN_count_plus_two_byte_identifiers'
    else:
        if requested[0] == 10:
            return dict(result, status='layout_not_reviewed', codes=None,
                        reason='Legacy Service0A layout is not established by retained sources')
        if len(data) != 7:
            raise ValueError('Legacy DTC fragment requires service plus three two-byte slots')
        count, body, layout = None, data[1:], 'legacy_three_slots_without_count'
    slots, codes = [], []
    for index in range(0, len(body), 2):
        pair = body[index:index + 2]
        code = decode.decode_dtc_bytes(pair)['codes'][0] if pair != b'\x00\x00' else None
        if code is None and count is not None:
            raise ValueError('CAN reported DTC count includes an empty 0000 identifier')
        slots.append({'slot': index // 2, 'raw_hex': pair.hex().upper(), 'code': code,
                      'status': 'reported_code' if code else 'empty_legacy_slot'})
        if code is not None:
            codes.append(code)
    return dict(result, status='positive_response', layout=layout, reported_count=count,
                codes=codes, slots=slots, decoded_count=len(codes),
                duplicate_codes=sorted({c for c in codes if codes.count(c) > 1}),
                complete_list_in_this_application_reply=count is not None,
                empty_fragment_does_not_prove_no_other_replies=count is None)


def decode_freeze(payload, protocol, request):
    requested = validate(protocol, request)
    if requested[0] != 2:
        raise ValueError('Expected Service02 PID/frame')
    data = application(payload)
    result = dict(common(data, protocol, requested), pid=f'{requested[1]:02X}',
                  frame_number=requested[2], frame_storage_status='not_established',
                  quantity_interpretation='not_selected', value=None)
    nr = negative(data, 2, result)
    if nr is not None:
        return nr
    if len(data) < 4 or data[:3] != bytes([0x42, *requested[1:]]):
        raise ValueError('Expected exact 42/PID/frame echo and data; frame mismatch is not a match')
    body, pid = data[3:], requested[1]
    result.update(status='positive_response', data_hex=body.hex().upper(),
                  quantity_interpretation='requires_explicit_pinned_core_interpretation')
    if requested[2] != 0:
        return dict(result, quantity_interpretation='manufacturer_additional_frame_layout_not_reviewed')
    if pid == 2:
        if len(body) != 2:
            raise ValueError('Freeze-frame cause DTC requires exactly two data bytes')
        codes = decode.decode_dtc_bytes(body)['codes']
        result.update(kind='freeze_frame_cause_DTC', cause_dtc=codes[0] if codes else None,
                      frame_storage_status='reported_stored' if codes else 'reported_not_stored',
                      quantity_interpretation='cause_DTC_only')
    elif pid in BITMAPS:
        if len(body) != 4:
            raise ValueError('Freeze-frame support bitmap requires exactly four data bytes')
        result.update(kind='freeze_frame_supported_PIDs', advertised_pids=decode.supported_pids(pid, body),
                      quantity_interpretation='Service02_bitmap_only_not_Service01_support',
                      terminal_reserved_bit_set=pid == 0xE0 and bool(body[-1] & 1))
    else:
        try:
            row = standard_core.selection(f'01{pid:02X}')
        except ValueError:
            result['quantity_interpretation'] = 'PID_formula_outside_selected_review'
        else:
            if not row['byte_width'] <= len(body) <= row['byte_width'] + (pid in (8, 9)):
                raise ValueError('Truncated or excess selected freeze-frame quantity bytes')
            result['kind'] = 'selected_core_freeze_frame_quantity'
    return result


def interpret_freeze(root, payload, protocol, request):
    result = decode_freeze(payload, protocol, request)
    if result.get('kind') != 'selected_core_freeze_frame_quantity':
        return result
    row = standard_core.selection('01' + result['pid'])
    snapshot = standard_core.Snapshot(root)
    definition = snapshot.definition(row)
    result.update(unit=row['expected_source_unit'], source_issue_ids=row['source_issue_ids'],
                  source=standard_core.provenance(row, definition),
                  quantity_interpretation='selected_core_formula_with_original_Service02_context',
                  validity_note='Stored frame and cause must be established separately from the same ECU/frame/route; no current-value substitution or cross-event joining is performed.')
    return standard_core.interpret_quantity(snapshot, row, definition, bytes.fromhex(result['data_hex']), result)


def annotate(capture, protocol, request, root=None):
    requested = validate(protocol, request)
    field = 'freeze_frame_observation' if requested[0] == 2 else 'dtc_observation'
    for message in capture['messages']:
        message[field] = None
        if message.get('status') == 'does_not_match_request':
            continue
        try:
            if requested[0] == 2:
                message[field] = (decode_freeze(message['payload'], protocol, request) if root is None else
                                  interpret_freeze(root, message['payload'], protocol, request))
            else:
                message[field] = decode_dtcs(message['payload'], protocol, request)
        except ValueError as error:
            message['emissions_decode_issue'] = str(error)
    return capture


def decode_input(root, protocol, request, payload=None, text=None, receive_extension=None):
    requested = validate(protocol, request)
    if (payload is None) == (text is None):
        raise ValueError('Supply exactly one of payload or ATH1 ELM text')
    hashes = audit(root)
    if payload is not None:
        if receive_extension is not None:
            raise ValueError('Address extension applies only to ELM text')
        result = (interpret_freeze(root, payload, protocol, request) if requested[0] == 2 else
                  decode_dtcs(payload, protocol, request))
    else:
        capture = elm.parse_response(text, protocol, request, receive_extension)
        if len(capture['messages']) + len(capture['incomplete']) > 64:
            raise ValueError('At most64 replies/streams per supplied-text interpretation; retain larger captures for paginated owner inspection')
        result = {'capture': annotate(capture, protocol, request, root), 'limits': LIMITS}
    result['verified_source_sha256'] = hashes
    return result
