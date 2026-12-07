"""Operator-only synthetic VIN witnesses/mutations and independent parity digest."""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path

from . import catalog, toyota_catalog, toyota_vin


def build(root):
    path = root / 'toyota-vin-oracle.jsonl'
    temporary = path.with_suffix('.build.jsonl')
    cases = witnesses = impossible = source_rows = mutations = 0
    statuses = Counter()
    with toyota_vin.source(root) as matcher, temporary.open('w', encoding='utf-8') as stream:
        def record(args):
            nonlocal cases
            all_rows = []
            first = None
            while args['offset'] is not None:
                result = matcher.lookup(**args)
                first = first or result
                raw = json.dumps(result, ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()
                stream.write(json.dumps({'args': args, 'expected_sha256': hashlib.sha256(raw).hexdigest()}, separators=(',', ':')) + '\n')
                cases += 1
                all_rows.extend(r['source_row'] for r in result['results'])
                args = args | {'offset': result['next_offset']}
            return all_rows, first
        for region, entries in matcher.rows.items():
            for index, (row, _, _) in enumerate(entries):
                source_rows += 1
                raw = bytes.fromhex(row['vin_prefix_hex'])
                prefix = bytes(ord('0') if row['flags'] & (1 << i) else b for i, b in enumerate(raw))
                if any(b not in toyota_vin.ALPHABET for b in prefix):
                    impossible += 1
                    continue
                vin = prefix.decode('ascii') + '123456'  # Synthetic; no real VIN or check-digit claim.
                args = dict(region=region, vin=vin, category_id=row['category_id'], route_selector=row['route_selector'], offset=0)
                matched, result = record(args)
                assert index in matched, (region, index)
                witnesses += 1
                statuses[result['candidate_status']] += 1
                fixed = next((i for i in range(11) if not row['flags'] & (1 << i)), None)
                if fixed is not None:
                    other = '1' if vin[fixed] == '0' else '0'
                    matched, _ = record(args | {'vin': vin[:fixed] + other + vin[fixed+1:]})
                    assert index not in matched, (region, index, fixed)
                    mutations += 1
                if witnesses % 100 == 1:
                    record(args | {'category_id': None, 'route_selector': None})
    os.replace(temporary, path)
    result = {'source_rows': source_rows, 'synthetic_witnesses': witnesses, 'fixed_position_mutations': mutations,
        'incompatible_fixed_prefix_rows_without_allowed_witness': impossible, 'witness_candidate_status_counts': dict(statuses),
        'cases': cases, 'sha256': toyota_catalog.sha(path), 'review_sha256': toyota_catalog.sha(toyota_vin.REVIEW_PATH),
        'python_sha256': toyota_catalog.sha(Path(toyota_vin.__file__)),
        'vehicle_IO': False, 'source_code_executed': False, 'installed_ECU_binding': None}
    catalog.save(root / 'toyota-vin-oracle-build.json', result)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(build(args.root), indent=2))
