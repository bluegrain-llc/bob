"""Prepare local synthetic reference cases for the native phone-reading audit."""
import argparse
import hashlib
import json
from pathlib import Path

from . import catalog, standard_core


def build(root):
    # Audit all selected source/layout/arithmetic contracts before publishing.
    rows, hashes = standard_core.audit(root)
    cases = []
    for row in standard_core.REVIEW['metrics']:
        width = row['byte_width']
        last = (1 << (width * 8)) - 1
        for raw in sorted({0, 1, 127, 128, 254, 255, last // 2, last - 1, last}):
            payload = '41' + row['id'][2:] + raw.to_bytes(width, 'big').hex()
            cases.append({'request': row['id'], 'payload': payload,
                          'expected': standard_core.inspect(root, row['id'], payload)})
    for request, payload in [('0108', '410880FF'), ('0109', '410980FF'),
                             ('010C', '7F0111'), ('010C', '7F0178')]:
        cases.append({'request': request, 'payload': payload,
                      'expected': standard_core.inspect(root, request, payload)})
    document = {'schema_version': 1, 'origin': 'synthetic_not_vehicle_evidence',
                'review_sha256': hashlib.sha256(standard_core.REVIEW_PATH.read_bytes()).hexdigest(),
                'python_implementation_sha256': {name: hashlib.sha256((catalog.PACKAGE / name).read_bytes()).hexdigest()
                                                 for name in ['standard_core.py', 'decode.py', 'catalog.py']},
                'source_hashes': hashes, 'formula_count': len(rows), 'cases': cases}
    catalog.save(root / 'phone-core-oracle.json', document)
    return {'formula_count': len(rows), 'synthetic_cases': len(cases),
            'source_input_hashes': len(hashes), 'physical_validation': False}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(build(args.root), indent=2))
