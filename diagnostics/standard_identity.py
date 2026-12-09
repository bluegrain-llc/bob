"""Retained Service09 identity candidates. No IO to a vehicle, identity or fitment selection."""
import hashlib
import json
from pathlib import Path
import re

from . import catalog, elm

REVIEW = catalog.PACKAGE / 'standard-identity-reviews.json'
CAL_REVIEW = catalog.PACKAGE / 'toyota-calibration-reviews.json'
REQUESTS = tuple(f'09{pid:02X}' for pid in range(1, 7))
LIMITS = ('Reported full headers/protocol and user model/year claims remain unverified. '
          'Legacy checksums are retained but unchecked. VIN syntax/check digit, CALID, opaque CVN '
          'and prefix-stripped firmware fingerprints are distinct. No CALID/CVN pairing, installed '
          'engine/ECU binding, update eligibility, programming or vehicle selection is established.')


def _verified(root, path, digest):
    path = root / path
    if any(p.is_symlink() for p in (path, *path.parents)):
        raise ValueError('Identity source symlink rejected')
    with path.open('rb') as stream:
        raw = stream.read(16 * 1024 * 1024 + 1)
    if len(raw) > 16 * 1024 * 1024 or hashlib.sha256(raw).hexdigest() != digest:
        raise ValueError('Identity source integrity failure')


def sources(root):
    raw = REVIEW.read_bytes()
    review = json.loads(raw)
    for path, digest in review['source_sha256'].items():
        _verified(root, path, digest)
    return {'review_sha256': hashlib.sha256(raw).hexdigest(), 'source_hashes': review['source_sha256'],
            'references': review['sources'], 'source_integrity_verified': True}


def vin(raw):
    text = raw.decode('ascii') if all(b < 128 for b in raw) else None
    syntax = text is not None and re.fullmatch('[A-HJ-NPR-Z0-9]{17}', text) is not None
    expected = None
    if syntax:
        values = {c: int(c) for c in '0123456789'}
        for chars, digits in [('ABCDEFGH', '12345678'), ('JKLMNPR', '1234579'), ('STUVWXYZ', '23456789')]:
            values.update(zip(chars, map(int, digits)))
        total = sum(values[c] * w for c, w in zip(text, [8,7,6,5,4,3,2,10,0,9,8,7,6,5,4,3,2]))
        expected = 'X' if total % 11 == 10 else str(total % 11)
    return {'vin': text, 'syntax_valid': syntax, 'check_digit_status': 'not_evaluated_invalid_syntax' if not syntax else 'matches' if text[8] == expected else 'mismatch',
            'expected_check_digit': expected, 'check_digit_applicability': 'US_algorithm_only_market_not_established',
            'vehicle_identity_verified': False}


def records(pid, raw):
    width = {2:17, 4:16, 6:4}[pid]
    result = []
    for i in range(0, len(raw), width):
        block = raw[i:i+width]
        row = {'index': i//width, 'raw_hex': block.hex().upper()}
        if pid == 2:
            row.update(vin(block))
        elif pid == 4:
            text = block.rstrip(b'\0')
            row.update(calibration_id=text.decode('ascii') if text and all(32 <= b <= 126 for b in text) else None,
                       trailing_NUL_padding_bytes=len(block)-len(text))
        else:
            row['calibration_verification_number_hex'] = block.hex().upper()
        result.append(row)
    return result


def _parse(event):
    try:
        return elm.parse_response(event['text'], event['protocol'], event['request'], event.get('receive_extension'))
    except ValueError as error:
        return {'messages': [], 'incomplete': [], 'parse_issue': str(error), 'capture_complete': False}


def _count(events, index, protocol, ecu, pid, extension):
    attempts, unattributed = [], []
    for i, event in enumerate(events[:index]):
        if event['protocol'] != protocol or event.get('receive_extension') != extension:
            continue
        try:
            request = elm.request_bytes(event['request']).hex().upper()
        except ValueError:
            continue
        if request != f'09{pid-1:02X}':
            continue
        parsed = _parse(event)
        if 'parse_issue' in parsed:
            unattributed.append(i)
        elif any(m['ecu'] == ecu for m in parsed['messages'] + parsed['incomplete']):
            attempts.append((i, parsed))
    out = {'status':'missing_earlier_count', 'event_indices':[i for i, _ in attempts],
           'unattributed_count_event_indices':unattributed, 'value':None}
    if unattributed:
        out['status'] = 'unattributed_earlier_count_parse_error'
        return out
    if len(attempts) != 1:
        if attempts: out['status'] = 'multiple_earlier_count_events'
        return out
    parsed = attempts[0][1]
    replies = [m for m in parsed['messages'] if m['ecu'] == ecu]
    if 'parse_issue' in parsed or any(m['ecu'] == ecu for m in parsed['incomplete']) or len(replies) != 1:
        out['status'] = 'count_reply_missing_ambiguous_or_partial'
    else:
        data = bytes.fromhex(replies[0]['payload'])
        if len(data) != 3 or data[:2] != bytes([0x49,pid-1]):
            out['status'] = 'count_reply_not_positive_or_malformed'
        else:
            out.update(status='observed_earlier_count',value=data[2])
    return out


def interpret(events, event_index):
    event = events[event_index]
    request, protocol = elm.request_bytes(event['request']).hex().upper(), event['protocol']
    if request not in REQUESTS:
        raise ValueError('Expected Service09 InfoType01..06')
    pid = int(request[2:],16)
    parsed = _parse(event)
    out = {'request':request,'protocol':protocol,'groups':[],'parse_issue':parsed.get('parse_issue'),
           'incomplete':parsed['incomplete'],'vehicle_verified':False,'limits':LIMITS}
    ecus = sorted({m['ecu'] for m in parsed['messages'] + parsed['incomplete']})
    for ecu in ecus:
        replies = [(i,m) for i,m in enumerate(parsed['messages']) if m['ecu'] == ecu]
        positives = [(i,m) for i,m in replies if m['status'] == 'positive_response']
        row = {'ecu':ecu,'message_indices':[i for i,_ in replies], 'status':'identity_reply_missing', 'records':[], 'reported_count':None,
               'count_evidence':None,'sequence_observed':[], 'sequence_reordered':False}
        issues = []
        if any(m['ecu'] == ecu for m in parsed['incomplete']): issues.append('incomplete_same_address_stream')
        if len(positives) != len(replies): issues.append('nonpositive_or_mismatched_same_address_reply')
        payloads = [bytes.fromhex(m['payload']) for _,m in positives]
        data = None
        if pid % 2:
            if len(payloads) != 1 or len(payloads[0]) != 3:
                issues.append('malformed_or_duplicate_count_reply')
            else:
                count = payloads[0][2]
                row['reported_count'] = count
                valid = count == 1 if protocol >= 6 else count == 5 if pid == 1 else count > 0 and (pid != 3 or count % 4 == 0)
                if not valid: issues.append('invalid_message_count')
        elif protocol >= 6:
            if len(payloads) != 1 or len(payloads[0]) < 3:
                issues.append('malformed_or_duplicate_CAN_identity_reply')
            else:
                payload = payloads[0]
                count, width = payload[2], {2:17,4:16,6:4}[pid]
                row['reported_count'] = count
                if count == 0 or (pid == 2 and count != 1) or len(payload) != 3 + count * width:
                    issues.append('CAN_item_count_length_mismatch')
                else: data = payload[3:]
        else:
            count = _count(events,event_index,protocol,ecu,pid,event.get('receive_extension'))
            row['count_evidence'] = count
            row['reported_count'] = count['value']
            if count['status'] != 'observed_earlier_count': issues.append(count['status'])
            n = count['value']
            if n is not None and not (n == 5 if pid == 2 else n > 0 and (pid != 4 or n % 4 == 0)):
                issues.append('invalid_message_count')
            if any(len(p) != 7 for p in payloads): issues.append('legacy_block_length_mismatch')
            sequence = [p[2] for p in payloads if len(p) >= 3]
            row['sequence_observed'] = sequence
            if n is None or sorted(sequence) != list(range(1,n+1)):
                issues.append('legacy_sequence_missing_duplicate_or_outside_count')
            if not issues:
                row['sequence_reordered'] = sequence != sorted(sequence)
                data = b''.join(p[3:] for p in sorted(payloads,key=lambda p:p[2]))
                if pid == 2:
                    if data[:3] != b'\0\0\0': issues.append('legacy_VIN_fill_not_zero')
                    data = data[3:]
        row['issues'] = issues
        if not issues:
            row['status'] = 'message_count_observed' if pid % 2 else 'identity_observed_unverified'
            if data is not None: row['records'] = records(pid,data)
        else: row['status'] = 'identity_held'
        out['groups'].append(row)
    out['status'] = ('capture_parse_error' if out['parse_issue'] is not None else 'missing_identity_reply' if not out['groups'] else
                     'identity_observed_unverified' if any(g['status']=='identity_observed_unverified' for g in out['groups']) else
                     'message_count_observed' if any(g['status']=='message_count_observed' for g in out['groups']) else 'identity_held')
    out['identity_relationships'] = relationships(out['groups'])
    return out


def relationships(groups):
    raw_ecus = {}
    valid_vins = set()
    for group in groups:
        for row in group['records']:
            raw_ecus.setdefault(row['raw_hex'], set()).add(group['ecu'])
            if row.get('syntax_valid'): valid_vins.add(row['vin'])
    return {'shared_observed_identifiers':[{'raw_hex':raw,'ecus':sorted(ecus)} for raw,ecus in sorted(raw_ecus.items()) if len(ecus)>1],
            'VIN_conflict_status':'conflicting_observed_VINs' if len(valid_vins)>1 else 'no_conflict_in_this_event' if valid_vins else 'no_syntax_valid_VIN_observed',
            'comparison_scope':'this_event_only_no_cross_event_or_ECU_identity_selection'}


def calibration_matches(root, groups, vehicle_claim):
    """Exact observed CALIDs only; never filter away conflicts using supplied model/year."""
    raw = CAL_REVIEW.read_bytes()
    review = json.loads(raw)
    doc = review['document']
    _verified(root, 'manufacturer-references/toyota-calibrations/'+doc['file'],doc['sha256'])
    results = []
    for group in groups:
        ids = [r['calibration_id'] for r in group['records'] if r.get('calibration_id') is not None]
        matches = []
        for value in ids:
            candidates = []
            for i,row in enumerate(review['configurations']):
                if value not in row['previous_calibration_ids'] + row['new_calibration_ids']: continue
                candidates.append({'source_row':i,'configuration':row,'claim_dataset_matches':vehicle_claim.get('dataset') == row['dataset'],
                                   'claim_year_matches':vehicle_claim.get('year') in row['model_years']})
            matches.append({'calibration_id':value,'candidates':candidates})
        sets = [{r['source_row'] for r in m['candidates']} for m in matches]
        common = sorted(set.intersection(*sets)) if sets else []
        status = ('missing_identity' if not ids else 'missing_source_match' if any(not s for s in sets) else
                  'conflicting_source_matches' if not common else 'shared_source_candidates' if len(common)>1 else 'single_source_candidate_unverified')
        results.append({'ecu':group['ecu'],'status':status,'observations':matches,'common_source_rows':common})
    return {'scope':'Toyota_T-SB-0247-12_Rev1_only','groups':results,'review_sha256':hashlib.sha256(raw).hexdigest(),
            'source':doc,'vehicle_verified':False,'selected_vehicle':None,'selected_engine':None,
            'firmware_fingerprints':'not_compared_no_standard_to_source_prefix_contract', 'CVN_matching':'not_established'}


def retained(root, owner, capture_id, event_index, source_root):
    from . import captures
    captures.owner_key(owner)
    if not isinstance(capture_id,str) or not re.fullmatch('[a-f0-9]{64}',capture_id):
        raise ValueError('Expected full lowercase capture hash')
    path = root / 'captures' / (capture_id+'.json')
    if any(parent.is_symlink() for parent in (path,*path.parents)):
        raise ValueError('Capture symlink rejected')
    payload = captures._read(path)
    if hashlib.sha256(payload).hexdigest() != capture_id:
        raise ValueError('Capture integrity failure')
    doc = json.loads(payload,object_pairs_hook=captures._unique)
    if not isinstance(doc,dict):
        raise ValueError('Invalid retained capture document')
    if doc.get('owner') != owner:
        raise ValueError('Capture unavailable for configured owner')
    events = doc.get('events')
    if type(doc.get('schema_version')) is not int or doc['schema_version'] != 1 or not isinstance(events,list) or not 1 <= len(events) <= 64 or not isinstance(doc.get('vehicle'),dict) or doc.get('origin') not in captures.ORIGINS:
        raise ValueError('Invalid retained capture schema/events')
    for event in events:
        if not isinstance(event,dict) or type(event.get('protocol')) is not int or not 1 <= event['protocol'] <= 9 or not isinstance(event.get('request'),str) or not isinstance(event.get('text'),str):
            raise ValueError('Invalid retained event')
    if type(event_index) is not int or not 0 <= event_index < len(events):
        raise ValueError('Capture event index out of range')
    result = interpret(events,event_index)
    result.update(capture_id=capture_id,raw_sha256=capture_id,raw_integrity_verified=True,
                  vehicle_claim=doc['vehicle'],origin=doc['origin'],source=sources(source_root),
                  raw_event=events[event_index],
                  decoder_sha256=hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                  transport_decoder_sha256=hashlib.sha256(Path(elm.__file__).read_bytes()).hexdigest())
    if result['request'] == '0904':
        try:
            result['source_candidates'] = calibration_matches(source_root,result['groups'],doc['vehicle'])
        except (OSError,ValueError):
            try:
                review_bytes = CAL_REVIEW.read_bytes()
                source, review_hash = json.loads(review_bytes)['document'], hashlib.sha256(review_bytes).hexdigest()
            except (OSError,ValueError,KeyError):
                source, review_hash = None, None
            result['source_candidates'] = {'status':'calibration_reference_unavailable','available':False,
                                           'source_issue':'missing_or_failed_reference_integrity',
                                           'source':source,'review_sha256':review_hash,
                                           'selected_vehicle':None,'selected_engine':None,
                                           'vehicle_verified':False,'scope':'Toyota_T-SB-0247-12_Rev1_only'}
    return result
