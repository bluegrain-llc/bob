"""Source VIN-pattern candidates, separate from installed vehicle/ECU identity."""
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import zlib

from . import catalog, toyota_catalog, toyota_vehicle

REVIEW_PATH = catalog.PACKAGE / 'toyota-vin-reviews.json'
REGIONS = ('NA', 'EU', 'JP')
ALPHABET = b'0123456789ABCDEFGHJKLMNPRSTUVWXYZ'
PAGE = 20
SMALL = 2 * 1024 * 1024


def _validated(region, vin, category_id, route_selector, offset):
    if (region not in REGIONS or not isinstance(vin, str) or len(vin) != 17
            or any(ord(c) not in ALPHABET for c in vin) or vin == '0' * 17
            or type(offset) is not int or not 0 <= offset <= 100000
            or (category_id is None) != (route_selector is None)
            or (category_id is not None and (type(category_id) is not int or not 1 <= category_id <= 65535))
            or (route_selector is not None and (type(route_selector) is not int or not 0 <= route_selector <= 255))):
        raise ValueError('Expected Toyota region, VIN syntax, paired source category/selector and bounded offset')


def _relative(name):
    if not isinstance(name, str) or not name or name.startswith('/') or any(p in ('', '.', '..') for p in name.split('/')):
        raise ValueError('Unsafe Toyota VIN evidence path')
    return Path(name)


def _regular(path):
    if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
            or path.stat().st_size > SMALL):
        raise ValueError('Missing, changed or unsafe Toyota VIN evidence')
    return path.read_bytes()


def _review():
    review = json.loads(REVIEW_PATH.read_bytes())
    vehicle = json.loads(toyota_vehicle.REVIEW_PATH.read_bytes())
    if (review['schema_version'] != 1 or review['kind'] != 'vin11-wildcard-source-candidates-v1'
            or review['vehicle_review_sha256'] != toyota_catalog.sha(toyota_vehicle.REVIEW_PATH)
            or review['prefix_bytes'] != 11 or review['wildcard_rule'] != 'bit_i_set_ignores_prefix_position_i'
            or any(review[k] != vehicle[k] for k in ('source_id', 'repository', 'commit', 'folder'))):
        raise ValueError('Toyota VIN review disagrees with vehicle review')
    return review


def build_decisions(root=catalog.DEFAULT_ROOT):
    """Operator-only extraction of reviewed data; never executes upstream code."""
    review = _review()
    regions, hashes = {}, {}
    with toyota_vehicle.source(root) as (db, _, provenance):
        for region in REGIONS:
            rows = list(db.execute('''SELECT b.data FROM source_document_parts b
                JOIN source_pointers p ON p.id=b.pointer_id JOIN source_documents d ON d.id=b.document_id
                WHERE d.member='index.json' AND p.pointer=?''', ('/regions/' + region + '/vin_decision',)))
            if len(rows) != 1 or len(rows[0][0]) > SMALL:
                raise ValueError('Missing or ambiguous Toyota VIN source part')
            blob = rows[0][0]
            if blob[:4] == bytes.fromhex('28B52FFD'):
                try:
                    from compression import zstd
                except ImportError as error:
                    raise ValueError('Python3.14 needed only for VIN evidence extraction') from error
                decoder = zstd.ZstdDecompressor()
            else:
                decoder = zlib.decompressobj()
            data = decoder.decompress(blob, SMALL + 1)
            if len(data) > SMALL or not decoder.eof or decoder.unused_data:
                raise ValueError('Invalid Toyota VIN source compression')
            hashes[region] = hashlib.sha256(data).hexdigest()
            regions[region] = json.loads(data)['rows']
        base = json.loads(toyota_catalog.REVIEW_PATH.read_bytes())
        document = {'schema_version': 1, 'source_db_sha256': base['hashes'][base['database']],
                    'source_part_sha256': hashes, 'regions': regions}
        raw = (json.dumps(document, separators=(',', ':')) + '\n').encode()
        if hashes != review['source_part_sha256'] or hashlib.sha256(raw).hexdigest() != review['decision_sha256']:
            raise ValueError('Toyota VIN extraction disagrees with reviewed digest')
        path = root / _relative(review['folder']) / _relative(review['decision_file'])
        if any(p.is_symlink() for p in (path, *path.parents)):
            raise ValueError('Unsafe Toyota VIN evidence destination')
        if path.exists() and _regular(path) != raw:
            raise ValueError('Existing Toyota VIN evidence changed')
        temporary = path.with_suffix('.build.json')
        if temporary.exists() or temporary.is_symlink():
            raise ValueError('Toyota VIN extraction temporary file already exists')
        with temporary.open('xb') as stream:
            stream.write(raw)
        os.replace(temporary, path)
    return inventory(root)


class Matcher:
    def __init__(self, db, review, provenance, document):
        self.db, self.review, self.provenance = db, review, provenance
        self.rows, self.cache = {}, {}
        if (document['schema_version'] != 1 or document['source_part_sha256'] != review['source_part_sha256']
                or set(document['regions']) != set(REGIONS)):
            raise ValueError('Toyota VIN extraction metadata disagrees with review')
        for region in REGIONS:
            rows = document['regions'][region]
            if len(rows) != review['region_row_counts'][region]:
                raise ValueError('Toyota VIN row count disagrees with review')
            compiled = []
            for row in rows:
                if (set(row) != {'category_id', 'route_selector', 'vehicle_type', 'flags', 'vin_prefix_hex'}
                        or any(type(row[k]) is not int or not 0 <= row[k] <= 65535
                               for k in ('category_id', 'vehicle_type', 'flags', 'route_selector'))
                        or row['category_id'] == 0 or row['route_selector'] > 255
                        or not isinstance(row['vin_prefix_hex'], str) or len(row['vin_prefix_hex']) != 22
                        or any(c not in '0123456789abcdefABCDEF' for c in row['vin_prefix_hex'])):
                    raise ValueError('Invalid Toyota VIN source pattern')
                prefix = bytes.fromhex(row['vin_prefix_hex'])
                mask = bytes(0 if row['flags'] & (1 << i) else 255 for i in range(11))
                compiled.append((row, int.from_bytes(prefix, 'big'), int.from_bytes(mask, 'big')))
            self.rows[region] = compiled

    def link(self, region, row):
        key = region, row['vehicle_type'], row['category_id'], row['route_selector']
        if key in self.cache:
            return self.cache[key]
        if row['vehicle_type'] == 0:
            result = {'status': 'source_vehicle_target_missing', 'vehicle': None, 'matching_connection_count': 0}
            self.cache[key] = result
            return result
        rid = self.db.execute('SELECT id FROM search_regions WHERE name=?', (region,)).fetchone()
        if rid is None:
            raise ValueError('Unknown Toyota source region')
        targets = list(self.db.execute('SELECT v.id,n.value,v.install_count FROM vehicle_definitions v '
            'JOIN text_values n ON n.id=v.name_id WHERE v.region_id=? AND v.vehicle_type=?', (rid[0], row['vehicle_type'])))
        if len(targets) > 1:
            raise ValueError('Ambiguous Toyota source vehicle target')
        result = {'status': 'source_vehicle_target_missing', 'vehicle': None, 'matching_connection_count': 0}
        if targets:
            vid, name, count = targets[0]
            vehicle = toyota_vehicle._vehicle((row['vehicle_type'], name, count))
            entries = toyota_vehicle._connections(self.db, rid[0], region, vid, count)
            linked = [c for e in entries if (c := e.get('connection')) and c['category_id'] == row['category_id']
                      and c['route_selector'] == row['route_selector'] and c['has_route']
                      and c['category_status'] == 'source_category' and c['route_status'] == 'source_route_descriptor']
            result = {'status': 'source_chain_present' if linked else 'source_category_route_chain_missing',
                      'vehicle': vehicle, 'matching_connection_count': len(linked)}
        self.cache[key] = result
        return result

    def lookup(self, region, vin, category_id=None, route_selector=None, offset=0):
        _validated(region, vin, category_id, route_selector, offset)
        value = int.from_bytes(vin[:11].encode('ascii'), 'big')
        matches = [(index, row, self.link(region, row)) for index, (row, prefix, mask) in enumerate(self.rows[region])
                   if (category_id is None or (row['category_id'], row['route_selector']) == (category_id, route_selector))
                   and ((value ^ prefix) & mask) == 0]
        targets = {r['vehicle_type'] for _, r, link in matches if link['vehicle'] is not None}
        unresolved = sum(link['status'] != 'source_chain_present' for _, _, link in matches)
        status = ('no_source_pattern_match' if not matches else 'unresolved_source_links' if unresolved
                  else 'multiple_source_vehicle_candidates' if len(targets) != 1 else 'unique_source_vehicle_candidate')
        results = [{'source_row': i, **row, 'wildcard_positions_zero_based': [j for j in range(11) if row['flags'] & (1 << j)],
                    'unknown_flag_bits': row['flags'] & ~2047, 'link': link} for i, row, link in matches[offset:offset + PAGE]]
        return {'region': region, 'category_id': category_id, 'route_selector': route_selector,
            'vin_context': {'syntax_only': True, 'check_digit_validated': False, 'prefix_bytes_used': 11,
                            'serial_suffix_used': False, 'observed_identity': False},
            'source': self.provenance, 'limits': self.review['limits'], 'offset': offset,
            'total_entries': len(matches), 'distinct_known_source_vehicle_types': len(targets),
            'unresolved_matched_rows': unresolved, 'candidate_status': status,
            'candidate_vehicle_type': next(iter(targets)) if status == 'unique_source_vehicle_candidate' else None,
            'candidate_gate': 'our_exact_region_vehicle_category_route_chain_check_separate_from_source_pattern_match',
            'results': results, 'next_offset': offset + len(results) if offset + len(results) < len(matches) else None,
            'installed_ECU_binding': None, 'live_vehicle_connection': False, 'auto_execute': False}


@contextmanager
def source(root):
    review = _review()
    with toyota_vehicle.source(root) as (db, _, provenance):
        raw = _regular(root / _relative(review['folder']) / _relative(review['decision_file']))
        if hashlib.sha256(raw).hexdigest() != review['decision_sha256']:
            raise ValueError('Toyota VIN evidence digest disagrees with review')
        document = json.loads(raw)
        base = json.loads(toyota_catalog.REVIEW_PATH.read_bytes())
        if document['source_db_sha256'] != base['hashes'][base['database']]:
            raise ValueError('Toyota VIN extraction database differs from reviewed source')
        yield Matcher(db, review, {**provenance, 'vin_review_sha256': toyota_catalog.sha(REVIEW_PATH),
                     'vin_decisions_sha256': review['decision_sha256']}, document)


def inspect(root, region, vin, category_id=None, route_selector=None, offset=0):
    _validated(region, vin, category_id, route_selector, offset)
    with source(root) as matcher:
        return matcher.lookup(region, vin, category_id, route_selector, offset)


def inventory(root):
    with source(root) as matcher:
        counts = {}
        for region, rows in matcher.rows.items():
            raw = [r for r, _, _ in rows]
            counts[region] = {'source_rows': len(raw), 'target_zero_rows': sum(r['vehicle_type'] == 0 for r in raw),
                'duplicate_rows': len(raw) - len({json.dumps(r, sort_keys=True) for r in raw}),
                'fixed_prefix_incompatible_with_VIN_syntax': sum(any(b not in ALPHABET and not r['flags'] & (1 << i)
                    for i, b in enumerate(bytes.fromhex(r['vin_prefix_hex']))) for r in raw),
                'rows_with_exact_source_chain': sum(matcher.link(region, r)['status'] == 'source_chain_present' for r in raw)}
        return {'source': matcher.provenance, 'counts': counts, 'limits': matcher.review['limits'],
                'installed_ECU_binding': None, 'vehicle_IO': False}


def records(root):
    review = json.loads(REVIEW_PATH.read_bytes())
    if not (root / review['folder'] / review['decision_file']).exists():
        return
    data = inventory(root)
    yield {'kind': 'toyota_vin_inventory_reference', 'scope': 'Toyota:source_VIN11_candidates',
           'key': 'toyota-source-vin:inventory', 'definition': data, 'provenance': data['source'], 'vehicle_verified': False}


if __name__ == '__main__':
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('build-decisions', 'inventory'))
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(build_decisions(args.root) if args.command == 'build-decisions' else inventory(args.root), indent=2))
