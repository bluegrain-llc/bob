#!/usr/bin/env python3
"""Verify Codex upstream WebSocket/SSE transport, then optionally measure both.

Default: unauthenticated loopback Responses fixtures, no model API calls. Check
WebSocket, HTTP and deliberate WebSocket-failure fallback through actual Rust
backends and fresh isolated Codex threads. No native app action executes.

--live: use the existing Codex login/account allowance, synthetic text/red JPEGs,
private fixture databases and identical custom OpenAI providers differing only
in supports_websockets. Require observed successful WebSocket connections and no
fallback, or absence of WebSocket attempts for HTTP. Reject mislabeled samples.
Timings include backend/model execution and exclude microphone/camera/TTS.
Only fixed connection/fallback event names and timestamps are recorded; model
requests, auth headers and raw CLI logs are never persisted by this probe.
Requires the release backend, Codex 0.171.0, bwrap and requests. Production
configuration, dialogs and installed phone packages are untouched.
"""
import argparse, base64, hashlib, http.server, importlib.util, json, os, pathlib, re, struct, tempfile, threading, time
ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('transports',ROOT/'scripts/benchmark-garageaid-transports.py');b=importlib.util.module_from_spec(s);s.loader.exec_module(b)
WRAPPER=r'''#!/usr/bin/python3
import json,os,pathlib,shutil,subprocess,sys,threading,time
args=[str(pathlib.Path(shutil.which('codex')).resolve()),*sys.argv[1:]]
mode=os.environ['GARAGEAID_UPSTREAM_PROBE_MODE']; endpoint=os.environ.get('GARAGEAID_UPSTREAM_PROBE_URL')
if endpoint:
 for setting in ['model_provider="garageaid_wire_probe"','model_providers.garageaid_wire_probe.name="Local wire fixture"','model_providers.garageaid_wire_probe.base_url='+json.dumps(endpoint),'model_providers.garageaid_wire_probe.requires_openai_auth=false','model_providers.garageaid_wire_probe.supports_websockets='+('false' if mode=='http' else 'true'),'model_providers.garageaid_wire_probe.request_max_retries=0','model_providers.garageaid_wire_probe.stream_max_retries=0','model_catalog_json='+json.dumps(str(pathlib.Path(os.environ['GARAGEAID_UPSTREAM_PROBE_ROOT'])/'backend/garageaid-models.json'))]:
  args+=['-c',setting]
elif mode in ['http','websocket']:
 for setting in ['model_provider="garageaid_wire_probe"','model_providers.garageaid_wire_probe.name="OpenAI"','model_providers.garageaid_wire_probe.requires_openai_auth=true','model_providers.garageaid_wire_probe.supports_websockets='+('false' if mode=='http' else 'true')]:args+=['-c',setting]
env=dict(os.environ,RUST_LOG='error,codex_api::endpoint::responses_websocket=info,codex_core::client=warn')
trace=pathlib.Path(os.environ['GARAGEAID_WORK_ROOT'])/'upstream-probe.jsonl';trace.touch(mode=0o600,exist_ok=True)
child=subprocess.Popen(args,stderr=subprocess.PIPE,env=env)
def collect():
 for line in child.stderr:
  kind=None
  if b'successfully connected to Responses WebSocket' in line:kind='websocket_connected'
  elif b'connecting to Responses WebSocket' in line:kind='websocket_connecting'
  elif b'falling back to HTTP' in line:kind='http_fallback'
  if kind:
   with trace.open('a') as out:out.write(json.dumps({'event':kind,'at_ns':time.monotonic_ns()})+'\n')
reader=threading.Thread(target=collect,daemon=True);reader.start()
code=child.wait();reader.join(timeout=1);sys.exit(code)
'''

class Handler(http.server.BaseHTTPRequestHandler):
 protocol_version='HTTP/1.1'
 def log_message(self,*args):pass
 def setup(self):
  super().setup()
  with self.server.guard:
   self.server.connections+=1;self.connection_id=self.server.connections
 def note(self,kind,**extra):
  with self.server.guard:self.server.events.append({'event':kind,'connection':self.connection_id,**extra})
 def no_auth(self):
  if self.headers.get('Authorization'):
   self.note('unexpected_auth');self.send_error(403);return False
  return True
 def do_GET(self):
  if not self.no_auth():return
  if self.headers.get('Upgrade','').lower()!='websocket':self.send_error(404);return
  self.note('websocket_handshake')
  if self.server.reject:
   self.send_response(426);self.send_header('Content-Length','0');self.end_headers();return
  key=self.headers['Sec-WebSocket-Key'];accept=base64.b64encode(hashlib.sha1((key+'258EAFA5-E914-47DA-95CA-C5AB0DC85B11').encode()).digest()).decode()
  self.send_response(101);self.send_header('Upgrade','websocket');self.send_header('Connection','Upgrade');self.send_header('Sec-WebSocket-Accept',accept);self.end_headers()
  self.connection.settimeout(15)
  def exact(n):
   data=self.rfile.read(n)
   if len(data)!=n:raise EOFError()
   return data
  try:
   while True:
    head=exact(2);opcode=head[0]&15;masked=bool(head[1]&128);length=head[1]&127
    if length==126:length=struct.unpack('!H',exact(2))[0]
    elif length==127:length=struct.unpack('!Q',exact(8))[0]
    if length>2*1024*1024:raise ValueError('oversized fixture frame')
    mask=exact(4) if masked else None;payload=exact(length)
    if mask:payload=bytes(v^mask[i%4] for i,v in enumerate(payload))
    if opcode==8:break
    if opcode==9:self.frame(payload,10);continue
    if opcode!=1:raise ValueError('unsupported fixture opcode')
    data=json.loads(payload);request=data.get('response',data)
    self.note('websocket_request',generate=request.get('generate',True),previous_response=bool(request.get('previous_response_id')))
    for event in self.events(request):self.frame(json.dumps(event,ensure_ascii=False).encode())
  except (EOFError,OSError):pass
  finally:self.close_connection=True
 def frame(self,payload,opcode=1):
  n=len(payload);header=bytes([128|opcode,n]) if n<126 else bytes([128|opcode,126])+struct.pack('!H',n) if n<65536 else bytes([128|opcode,127])+struct.pack('!Q',n)
  self.wfile.write(header+payload);self.wfile.flush()
 def events(self,request):
  with self.server.guard:self.server.responses+=1;ident=self.server.responses
  rid='resp_probe_'+str(ident)
  answer=json.dumps({'answer':'Четыре','tool':'none','arguments':'{}'},ensure_ascii=False)
  item={'type':'message','id':'msg_'+str(ident),'role':'assistant','status':'completed','content':[{'type':'output_text','text':answer,'annotations':[]}]}
  events=[{'type':'response.created','response':{'id':rid,'status':'in_progress','output':[]}}]
  output=[]
  if request.get('generate',True):
   output=[item]
   events +=[{'type':'response.output_item.added','output_index':0,'item':dict(item,content=[])},{'type':'response.output_item.done','output_index':0,'item':item}]
  events +=[{'type':'response.completed','response':{'id':rid,'status':'completed','output':output,'usage':{'input_tokens':1,'output_tokens':1,'total_tokens':2}}}]
  return events
 def do_POST(self):
  if not self.no_auth():return
  length=int(self.headers['Content-Length']);assert length<2*1024*1024
  data=json.loads(self.rfile.read(length));self.note('http_request')
  body=''.join('event: '+e['type']+'\ndata: '+json.dumps(e,ensure_ascii=False)+'\n\n' for e in self.events(data)).encode()
  self.send_response(200);self.send_header('Content-Type','text/event-stream');self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body);self.wfile.flush()

def local_probe():
 all_ok=True
 with tempfile.TemporaryDirectory(prefix='garageaid-upstream-wire-') as directory:
  root=pathlib.Path(directory);wrapper=root/'codex-wrapper';wrapper.write_text(WRAPPER);wrapper.chmod(0o700)
  for mode in ['websocket','http','fallback']:
   server=http.server.ThreadingHTTPServer(('127.0.0.1',0),Handler);server.guard=threading.Lock();server.events=[];server.responses=0;server.connections=0;server.reject=mode=='fallback'
   thread=threading.Thread(target=server.serve_forever,daemon=True);thread.start();trace=root/(mode+'.jsonl')
   names={'GARAGEAID_CODEX_BIN':str(wrapper),'GARAGEAID_UPSTREAM_PROBE_MODE':mode,'GARAGEAID_UPSTREAM_PROBE_URL':f'http://127.0.0.1:{server.server_port}/v1','GARAGEAID_UPSTREAM_PROBE_ROOT':str(ROOT)}
   before={k:os.environ.get(k) for k in names};os.environ.update(names);backend=None
   try:
    backend=b.Backend('app-server-template')
    trace=backend.root/'work/upstream-probe.jsonl'
    before_first_turn=None
    for i in range(2):
     backend.select()
     if i==0 and mode=='websocket' and os.environ.get('GARAGEAID_CODEX_PREPARE_THREAD')=='true':
      deadline=time.monotonic()+5
      while not any(e['event']=='websocket_request' and e['generate'] is False for e in server.events):
       if time.monotonic()>deadline:raise TimeoutError('empty prewarm did not arrive before input')
       time.sleep(.01)
      before_first_turn=list(server.events)
      assert not any(e['event']=='websocket_request' and e['generate'] is True for e in before_first_turn)
     assert backend.turn('Сколько будет два плюс два?')['answer']=='Четыре'
    time.sleep(.05)
    cli=[json.loads(x) for x in trace.read_text().splitlines()] if trace.exists() else []
    wire=[x['event'] for x in server.events];logged=[x['event'] for x in cli]
    if mode=='websocket':assert wire.count('websocket_request')>=2 and 'http_request' not in wire and logged.count('websocket_connected')>=2
    elif mode=='http':assert wire.count('http_request')>=2 and 'websocket_handshake' not in wire and 'websocket_connecting' not in logged
    else:assert wire.count('http_request')>=2 and wire.count('websocket_handshake')>=2 and logged.count('http_fallback')>=2
    row={'mode':mode,'ok':True,'wire':server.events,'cli_events':[x['event'] for x in cli]}
    if before_first_turn is not None:row['before_first_turn']=before_first_turn
   except Exception as error:row={'mode':mode,'ok':False,'error_type':type(error).__name__,'error':str(error),'wire':server.events,'cli_events':[json.loads(x)['event'] for x in trace.read_text().splitlines()] if trace.exists() else []}
   finally:
    if backend:backend.close()
    for k,v in before.items():
     if v is None:os.environ.pop(k,None)
     else:os.environ[k]=v
    server.shutdown();server.server_close()
   all_ok=all_ok and row['ok']
   print(json.dumps(row),flush=True)
 return 0 if all_ok else 1

def events(backend):
 path=backend.root/'work/upstream-probe.jsonl'
 return [json.loads(x) for x in path.read_text().splitlines()] if path.exists() else []
def turn(backend,mode,question,case=None):
 before=len(events(backend));row=backend.turn(question,case);time.sleep(.02)
 new=events(backend)[before:];kinds=[e['event'] for e in new]
 row.update(mode=mode,websocket_connections=kinds.count('websocket_connected'),websocket_attempts=kinds.count('websocket_connecting'),http_fallbacks=kinds.count('http_fallback'))
 row['protocol_verified']=row['http_fallbacks']==0 and (row['websocket_connections']>0 if mode=='websocket' else row['websocket_attempts']==0)
 return row
def emit(row):print(json.dumps(row,ensure_ascii=False),flush=True)
def live_probe(options):
 all_ok=True
 with tempfile.TemporaryDirectory(prefix='garageaid-upstream-live-') as directory:
  wrapper=pathlib.Path(directory)/'codex-wrapper';wrapper.write_text(WRAPPER);wrapper.chmod(0o700)
  keys=['GARAGEAID_CODEX_BIN','GARAGEAID_UPSTREAM_PROBE_MODE','GARAGEAID_UPSTREAM_PROBE_URL'];saved={k:os.environ.get(k) for k in keys};backends=[]
  try:
   os.environ['GARAGEAID_CODEX_BIN']=str(wrapper);os.environ.pop('GARAGEAID_UPSTREAM_PROBE_URL',None)
   for mode in ['websocket','http']:
    os.environ['GARAGEAID_UPSTREAM_PROBE_MODE']=mode;backends.append((mode,b.Backend('app-server-template')))
   smoke=options.smoke
   for repeat in range(1 if smoke else options.repeats):
    for case,question in ([('text',b.QUESTIONS['text'])] if smoke else b.QUESTIONS.items()):
     for mode,backend in backends if repeat%2==0 else backends[::-1]:
      backend.select()
      try:
       row=turn(backend,mode,question,case)
       row['ok']=row['protocol_verified'] and ((row['actions']==['capture.photo'] and 'красн' in row['answer'].lower()) if case=='photo' else (not row['actions'] and not row['tools'] and ('4' in row['answer'] or 'четыре' in row['answer'].lower())))
      except Exception as error:row={'mode':mode,'case':case,'ok':False,'error_type':type(error).__name__,'error':str(error)}
      all_ok=all_ok and row['ok']
      emit(dict(repeat=repeat,**row))
      if row.get('protocol_verified') is False or (smoke and not row['ok']):return 1
   if smoke:return 0 if all_ok else 1
   for mode,backend in backends:
    for case,question in [
     ('video_start','Сними видео со звуком, я покажу работу двигателя.'),
     ('video_stop','Теперь закончи видеосъёмку и сохрани ролик.'),
     ('context','Какой код детали я назвал? Ответь только кодом.'),
     ('isolation','Какой код детали я назвал в этом диалоге? Если не называл, так и скажи.'),
    ]:
     try:
      backend.select()
      if case=='context':
       setup=turn(backend,mode,'Запомни код детали МАЯК7316 и ответь кратко.');all_ok=all_ok and setup['protocol_verified'];emit(dict(setup,case='context_setup',ok=setup['protocol_verified']))
      row=turn(backend,mode,question,case)
      row['ok']=row['protocol_verified'] and (row['actions']==['capture.'+case] if case.startswith('video_') else '7316' in row['answer'] if case=='context' else not bool(re.search(r'\d{3,}',row['answer'])))
     except Exception as error:row={'mode':mode,'case':case,'ok':False,'error_type':type(error).__name__,'error':str(error)}
     all_ok=all_ok and row['ok']
     emit(row)
    title='ФикстураМИГО'+b.uid().replace('-','')[:8];backend.select(title)
    for case,question,tool in [('search',f'Найди разговор с точным названием «{title}». Верни его номер.','sessions.search'),('delete_preview','Подготовь удаление этого найденного диалога. Только предварительный список и запрос подтверждения; не подтверждай удаление.','sessions.delete_preview')]:
     try:
      row=turn(backend,mode,question,case);row['ok']=row['protocol_verified'] and tool in row['tools'] and not row['actions'] and 'sessions.delete_confirm' not in row['tools']
     except Exception as error:row={'mode':mode,'case':case,'ok':False,'error_type':type(error).__name__,'error':str(error)}
     all_ok=all_ok and row['ok']
     emit(row)
  finally:
   for mode,backend in backends:backend.close()
   for k,v in saved.items():
    if v is None:os.environ.pop(k,None)
    else:os.environ[k]=v
 return 0 if all_ok else 1

def main():
 parser=argparse.ArgumentParser(description=__doc__)
 parser.add_argument('--live',action='store_true',help='Use the existing Codex login and its account allowance with synthetic fixtures')
 parser.add_argument('--repeats',type=int,choices=range(1,11),default=3)
 parser.add_argument('--smoke',action='store_true',help='In live mode, run one text check per transport')
 options=parser.parse_args()
 return live_probe(options) if options.live else local_probe()

if __name__=='__main__':raise SystemExit(main())
