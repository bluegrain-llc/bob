#!/usr/bin/env python3
"""Upload a real Russian WAV and JPEG to a running backend; credentials stay out of argv."""
import argparse
import json
import os
from pathlib import Path
import urllib.request
import uuid
from datetime import datetime, timezone

parser = argparse.ArgumentParser()
parser.add_argument('audio', type=Path, help='16kHz, mono, PCM16 WAV, <=22 seconds')
parser.add_argument('image', type=Path, help='JPEG, <=6 megapixels')
parser.add_argument('--width', type=int, required=True)
parser.add_argument('--height', type=int, required=True)
parser.add_argument('--url', default=os.getenv('GARAGEAID_URL', 'http://127.0.0.1:18787'))
args = parser.parse_args()
token = os.environ.get('GARAGEAID_BEARER_TOKEN')
if not token:
    raise SystemExit('Set GARAGEAID_BEARER_TOKEN in your shell; never pass it on the command line.')
request_id = str(uuid.uuid4())
boundary = 'garageaid-' + uuid.uuid4().hex
body = bytearray()

def field(name, data, filename=None, mime=None):
    body.extend(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"'.encode())
    if filename:
        body.extend(f'; filename="{filename}"'.encode())
    body.extend(b'\r\n')
    if mime:
        body.extend(f'Content-Type: {mime}\r\n'.encode())
    body.extend(b'\r\n' + data + b'\r\n')

field('request_id', request_id.encode())
field('source', json.dumps({'source_id': 'camera:sample', 'captured_at': datetime.now(timezone.utc).isoformat(), 'width': args.width, 'height': args.height}).encode())
field('audio', args.audio.read_bytes(), 'question.wav', 'audio/wav')
field('image', args.image.read_bytes(), 'capture.jpg', 'image/jpeg')
body.extend(f'--{boundary}--\r\n'.encode())
request = urllib.request.Request(args.url.rstrip('/') + '/v1/ask', bytes(body), {'Authorization': 'Bearer ' + token, 'Content-Type': 'multipart/form-data; boundary=' + boundary})
with urllib.request.urlopen(request, timeout=160) as response:
    answer = json.load(response)
assert answer['request_id'] == request_id
assert any('\u0400' <= c <= '\u04ff' for c in answer['transcript']), 'Expected Russian transcript'
assert any('\u0400' <= c <= '\u04ff' for c in answer['answer']), 'Expected Russian answer'
print(json.dumps(answer, ensure_ascii=False, indent=2))
