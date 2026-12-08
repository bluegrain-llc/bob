"""Independently expressed app facts; no vendor packages or observations."""
import hashlib
import json

from . import catalog


def records():
    path = catalog.PACKAGE / 'reader-capabilities.json'
    payload = path.read_bytes()
    document = json.loads(payload)
    sources = {row['id']: row for row in document['evidence']}
    for review in document['reviews']:
        yield {
            'kind': 'reader_app_capability_map',
            'key': review['id'],
            'scope': review['application'],
            'definition': review,
            'vehicle_verified': False,
            'auto_execute': False,
            'installed_binding': None,
            'provenance': {
                'review_file': path.name,
                'review_sha256': hashlib.sha256(payload).hexdigest(),
                'reviewed_at': document['reviewed_at'],
                'evidence': [sources[key] for key in review['evidence_ids']],
                'reuse': document['reuse'],
                'limits': document['limits'],
            },
        }
