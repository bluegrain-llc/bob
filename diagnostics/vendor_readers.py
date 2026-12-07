"""Selected vendor facts retain device controls and scope, not executable polls."""
import hashlib
import json

from . import catalog

REVIEW_PATH = catalog.PACKAGE / 'vendor-reader-reviews.json'
KIND = 'vendor_diagnostic_scope_reference'


def records(root):
    payload = REVIEW_PATH.read_bytes()
    review = json.loads(payload)
    if not all((root / d['path']).exists() for d in review['documents'].values()):
        return
    for document in review['documents'].values():
        path = root / document['path']
        if (any(p.is_symlink() for p in (path, *path.parents)) or not path.is_file()
                or path.stat().st_size > 2 * 1024 * 1024
                or hashlib.sha256(path.read_bytes()).hexdigest() != document['sha256']):
            raise ValueError('Vendor reader source integrity failure')
    for row in review['references']:
        document = review['documents'][row['document']]
        yield {'kind': KIND, 'key': row['key'], 'scope': row['scope'],
               'definition': {**row['facts'], 'source_revision': document.get('revision'),
                              'status': 'selected_vendor_facts_not_executable_polling_profile',
                              'auto_execute': False, 'vehicle_fitment_verified': False,
                              'physical_validation_required': False, 'healthy_reference': None},
               'vehicle_verified': False,
               'provenance': {**document, 'page': row['page'],
                              'url': document['url'] + (f"#page={row['page']}" if row['page'] else ''),
                              'review_file': REVIEW_PATH.name,
                              'review_sha256': hashlib.sha256(payload).hexdigest()}}
