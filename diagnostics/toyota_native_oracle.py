"""Prepare ignored synthetic parity evidence for the native Toyota decoder.

This is an operator audit command, never a model tool or vehicle operation.
It reads the reviewed local catalog and runs only our Python arithmetic.
"""
import argparse
from collections import Counter
import hashlib
import json
import os
from pathlib import Path

from . import catalog, toyota_did


def build(root):
    temporary = root / 'toyota-native-oracle.build.jsonl'
    destination = root / 'toyota-native-oracle.jsonl'
    counts = Counter()
    definitions = 0
    try:
        with toyota_did.source(root) as (db, base, review, _), temporary.open('w') as stream:
            header = {'schema_version': 1, 'database_sha256': base['hashes'][base['database']],
                      'python_module_sha256': hashlib.sha256(Path(toyota_did.__file__).read_bytes()).hexdigest(),
                      'patterns': ['00', 'A5'], 'origin': 'synthetic_not_vehicle_evidence'}
            stream.write(json.dumps(header) + '\n')
            fields = ['definition_id', 'signal_generation', 'decoder', 'bit_start', 'bit_end',
                      'mul', 'div', 'offset', 'decimal_point_count', 'signed', 'source_unit', 'pattern_count']
            sql = '''SELECT d.id,d.generation,decoder.value,l.bit_start,l.bit_end,d.mul,d.div,d.offset,
                d.decimal_point_count,d.signed,u.value,p.entry_count FROM signal_definitions d
                JOIN text_values decoder ON decoder.id=d.decoder_id
                LEFT JOIN signal_monitors sm ON sm.id=d.monitor_id
                LEFT JOIN signal_labels l ON l.id=COALESCE(d.label_id,sm.label_id)
                LEFT JOIN text_values u ON u.id=d.unit_id
                LEFT JOIN signal_pattern_sets p ON p.id=d.pattern_id ORDER BY d.id'''
            for raw in db.execute(sql):
                row = dict(zip(fields, raw))
                end = row['bit_end']
                size = end // 8 + 1 if type(end) is int and 0 <= end <= 32759 else 1
                probes = []
                for pattern in (b'\x00', b'\xA5'):
                    status, decoded = toyota_did.calculate(row, pattern * size)
                    probes.append({'status': status, 'decoded': decoded})
                    counts[status] += 1
                stream.write(json.dumps({'id': row['definition_id'], 'probes': probes},
                                        separators=(',', ':'), ensure_ascii=False) + '\n')
                definitions += 1
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)
    return {'source_definitions': definitions, 'synthetic_probes': sum(counts.values()),
            'synthetic_status_counts': dict(counts), 'vehicle_evidence': False,
            'path': str(destination), 'sha256': hashlib.sha256(destination.read_bytes()).hexdigest()}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(build(args.root), indent=2))
