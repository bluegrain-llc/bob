#!/usr/bin/python3
# Protocol fixture only, included by Rust tests; never launched in production.
import base64
import errno
import json
import os
import pathlib
import subprocess
import sys
import time
import tomllib
import uuid

assert not any(name in os.environ for name in
               ('OPENAI_API_KEY', 'GARAGEAID_BEARER_TOKEN', 'GEMINI_API_KEY', 'ANTHROPIC_API_KEY', 'DEEPSEEK_API_KEY'))

home, work = pathlib.Path(__HOME__), pathlib.Path(__WORK__)
config = tomllib.loads((home / 'config.toml').read_text())
assert set(config) == {'account_pool', 'cli_auth_credentials_store'}
assert config['account_pool']['strategy'] == 'fixture-auth'
assert not list((home / 'rules').iterdir())
assert not list((home / 'skills').iterdir())
assert not (home / 'AGENTS.md').read_text()
assert 'app-server' in sys.argv and '--strict-config' in sys.argv
assert 'features.shell_tool=false' in sys.argv
assert 'features.plugins=false' in sys.argv
assert 'model_reasoning_effort="none"' in sys.argv
assert 'thread_unload_delay_secs=0' in sys.argv
catalog_args = [arg for arg in sys.argv if arg.startswith('model_catalog_json=')]
if catalog_args:
    assert len(catalog_args) == 1
    path = pathlib.Path(json.loads(catalog_args[0].split('=', 1)[1]))
    assert path.parent == pathlib.Path.cwd()
    assert path.stat().st_mode & 0o777 == 0o600
    models = json.loads(path.read_text())['models']
    assert models and models[0]['slug'] == 'gpt-6.1-terra'
    assert models[0]['tool_mode'] == 'direct' and models[0]['shell_type'] == 'disabled'
    assert not models[0]['experimental_supported_tools'] and models[0]['apply_patch_tool_type'] is None
    for flag in ['agents.enabled=false', 'features.multi_agent_v2=false', 'features.goals=false',
                 'skills.include_instructions=false', 'tools.experimental_request_user_input.enabled=false',
                 'include_collaboration_mode_instructions=false']:
        assert flag in sys.argv
    try:
        with path.open('a') as file:
            file.write('must never change metadata')
        raise AssertionError('catalog was writable')
    except OSError as error:
        assert error.errno == errno.EROFS
    (work / 'catalog').write_text(str(path))
with (work / 'pids').open('a') as file:
    file.write(str(os.getpid()) + '\n')
threads = {}
cleanup_error = False
template_path = None
template_bytes = None

def send(value):
    print(json.dumps(value, ensure_ascii=False), flush=True)

for line in sys.stdin:
    request = json.loads(line)
    method, params = request['method'], request.get('params', {})
    if 'id' not in request:
        continue
    result = {}
    if method in ('thread/start', 'thread/fork'):
        if (work / 'hang-prepare').exists():
            child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
            (work / 'prepare-descendant').write_text(str(child.pid))
            time.sleep(60)
        if method == 'thread/fork':
            path = pathlib.Path(params['path'])
            content = path.read_bytes()
            assert len(content.splitlines()) == 1
            header = json.loads(content)
            assert set(header) == {'timestamp', 'type', 'payload'}
            assert header['type'] == 'session_meta'
            meta = header['payload']
            assert meta['id'] == meta['session_id']
            uuid.UUID(meta['id'])
            assert meta['base_instructions']['text'] == params['baseInstructions']
            assert meta['source'] == 'cli' and meta['history_mode'] == 'legacy'
            assert meta['model_provider'] == 'openai'
            assert pathlib.Path(meta['cwd']) == path.parent == pathlib.Path.cwd()
            assert path.stat().st_mode & 0o777 == 0o600
            assert params['threadId'] == '' and params['excludeTurns'] is True
            assert template_path is None or (template_path == str(path) and template_bytes == content)
            template_path, template_bytes = str(path), content
            try:
                with path.open('a') as file:
                    file.write('must never change source')
                raise AssertionError('template was writable')
            except OSError as error:
                assert error.errno == errno.EROFS
            assert path.read_bytes() == content
            with (work / 'templates').open('a') as file:
                file.write(json.dumps({'id': meta['id'], 'path': str(path)}) + '\n')
            if (work / 'fail-fork').exists():
                send({'id': request['id'], 'error': {'code': -32601, 'message': 'unsupported fork fixture'}})
                continue
        assert params['ephemeral'] and params['sandbox'] == 'read-only'
        assert params['approvalPolicy'] == 'never' and params['developerInstructions'] == ''
        assert params['config']['project_doc_max_bytes'] == 0
        assert 'capture.photo' in params['baseInstructions']
        assert params['model'] in ('gpt-6.1-terra', 'fixture-override')
        thread_id = 'thread-' + str(len(threads))
        threads[thread_id] = 0
        with (work / 'thread-details').open('a') as file:
            file.write(json.dumps({'id': thread_id, 'model': params['model'], 'cwd': params['cwd']}) + '\n')
        with (work / 'threads').open('a') as file:
            file.write(thread_id + '\n')
        result = {'thread': {'id': thread_id, 'ephemeral': not (work / 'non-ephemeral').exists()}}
    elif method == 'turn/start':
        with (work / 'turns').open('a') as file:
            file.write(params['threadId'] + '\n')
        tid = params['threadId']
        assert threads[tid] == 0
        threads[tid] += 1
        assert params['effort'] == 'none' and params['serviceTier'] == 'fast'
        assert params['outputSchema']['additionalProperties'] is False
        payload = json.loads(params['input'][0]['text'])
        assert len(params['input']) - 1 == payload['expected_images']
        if payload['expected_images']:
            decoded = base64.b64decode(params['input'][1]['url'].split(',', 1)[1])
            assert decoded == (bytes([7]) * 300000 if payload.get('large_image') else b'fixture-jpeg')
        mode = payload['fixture_mode']
        cleanup_error = mode == 'cleanup_error'
        if mode == 'hang':
            child = subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(60)'])
            (work / 'descendant').write_text(str(child.pid))
            time.sleep(60)
        if mode == 'native':
            send({'id': 'native-tool', 'method': 'item/commandExecution/requestApproval', 'params': {}})
            time.sleep(60)
        if mode == 'invalid':
            print('invalid-json', flush=True)
            continue
        if mode == 'error_event':
            send({'method': 'error', 'params': {'message': 'fixture untagged error'}})
            time.sleep(60)
        if mode == 'oversized_frame':
            print('x' * 200000, flush=True)
            continue
        result = {'turn': {'id': 'turn-' + tid}}
        if mode != 'early':
            send({'id': request['id'], 'result': result})
        if mode == 'echo':
            send({'method': 'item/completed', 'params': {'threadId': tid, 'turnId': 'turn-' + tid, 'item': {'type': 'userMessage', 'content': params['input']}}})
        text = json.dumps({'answer': 'Four', 'tool': 'none', 'arguments': '{}'}, ensure_ascii=False)
        if mode == 'oversized':
            text = 'x' * 16001
        send({'method': 'item/completed', 'params': {'threadId': 'stale-thread', 'turnId': 'stale-turn', 'item': {'type': 'agentMessage', 'text': 'do not accept'}}})
        send({'method': 'item/completed', 'params': {'threadId': tid, 'turnId': 'stale-turn', 'item': {'type': 'agentMessage', 'text': 'do not accept'}}})
        send({'method': 'item/completed', 'params': {'threadId': tid, 'turnId': 'turn-' + tid, 'item': {'type': 'agentMessage', 'text': text}}})
        send({'method': 'turn/completed', 'params': {'threadId': tid, 'turn': {'id': 'turn-' + tid, 'status': 'failed' if mode == 'failed' else 'completed'}}})
        if mode != 'early':
            continue
    elif method == 'thread/unsubscribe':
        with (work / 'unsubscribed').open('a') as file:
            file.write(params['threadId'] + '\n')
        if cleanup_error or (work / 'fail-unsubscribe').exists():
            send({'id': request['id'], 'error': {'code': -32603, 'message': 'fixture cleanup failure'}})
            continue
        result = {'status': 'unsubscribed'}
    send({'id': request['id'], 'result': result})
