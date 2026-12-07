#!/usr/bin/env python3
"""Opt-in synthetic Codex fresh-thread preparation benchmark.

Use --live to spend the existing Codex login/account allowance. No native app
capture executes. Each model step uses a unique ephemeral thread/private cwd,
forked from read-only metadata with no history. GarageAid supplies all fixture context.
Compare input-time creation with preparation 1.5 seconds before input. Record
preparation, response, first structured delta, cleanup and full-wall times. Both
variants use a persistent app-server; initialization is excluded. Photo phases
simulate capture and prepare each thread separately; this is not a phone timing
or the real Rust backend comparison. CLI stderr stays in private temporary files.
Requires Codex 0.171.0 and bwrap; production settings and dialogs are untouched.
"""
import argparse,collections,base64,importlib.util,json,os,pathlib,queue,signal,subprocess,tempfile,threading,time,tomllib,uuid
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('provider_bench',ROOT/'scripts/benchmark-garageaid-providers.py');bench=importlib.util.module_from_spec(spec);spec.loader.exec_module(bench)
def toml(value):
 if isinstance(value,dict):return '{'+','.join(json.dumps(k)+'='+toml(v) for k,v in value.items())+'}'
 if isinstance(value,list):return '['+','.join(toml(v) for v in value)+']'
 return json.dumps(value)
class Client:
 def __init__(self):
  self.temp=tempfile.TemporaryDirectory(prefix='garageaid-isolated-appserver-');self.root=pathlib.Path(self.temp.name)
  original=pathlib.Path.home()/'.codex';config=tomllib.loads((original/'config.toml').read_text())
  # Match exec's auth-routing allowlist; keep its values private.
  auth={k:v for k,v in config.items() if k in ('account_pool','cli_auth_credentials_store')}
  if 'secret_auth_storage' in config.get('features',{}):auth['features']={'secret_auth_storage':config['features']['secret_auth_storage']}
  filtered=self.root/'auth-routing.toml';filtered.write_text('\n'.join(json.dumps(k)+'='+toml(v) for k,v in auth.items()));filtered.chmod(0o600)
  empty=self.root/'empty';empty.mkdir();(self.root/'blank').write_text('')
  args=['bwrap','--die-with-parent','--ro-bind','/','/','--proc','/proc','--dev','/dev','--bind',str(original),str(original),'--bind',str(self.root),str(self.root),'--ro-bind',str(filtered),str(original/'config.toml')]
  for name in ('rules','skills'):
   if (original/name).exists():args+=['--ro-bind',str(empty),str(original/name)]
  for name in ('AGENTS.md','AGENTS.override.md'):
   if (original/name).exists():args+=['--ro-bind',str(self.root/'blank'),str(original/name)]
  args+=['--','codex','app-server','--strict-config','--listen','stdio://','-c','approval_policy="never"','-c','sandbox_mode="read-only"','-c','project_doc_max_bytes=0']
  for setting in (ROOT/'backend/src/codex_profile.txt').read_text().splitlines():args+=['-c',setting]
  self.errors=open(self.root/'agent.stderr','w');os.chmod(self.root/'agent.stderr',0o600)
  self.process=subprocess.Popen(args,cwd=self.root,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=self.errors,text=True,start_new_session=True,env={k:v for k,v in os.environ.items() if k not in ('OPENAI_API_KEY','GARAGEAID_BEARER_TOKEN','GEMINI_API_KEY','ANTHROPIC_API_KEY','DEEPSEEK_API_KEY')})
  self.messages=queue.Queue();self.pending=collections.deque();self.seq=0
  def read():
   try:
    for line in self.process.stdout:
     self.messages.put(json.loads(line))
   finally:self.messages.put(None)
  threading.Thread(target=read,daemon=True).start()
  self.call('initialize',{'clientInfo':{'name':'garageaid_latency_bench','version':'0.4.5'},'capabilities':{'experimentalApi':True}})
  self.send({'method':'initialized','params':{}})
 def send(self,obj):self.process.stdin.write(json.dumps(obj,ensure_ascii=False)+'\n');self.process.stdin.flush()
 def receive(self,deadline):
  return self.pending.popleft() if self.pending else self.receive_wire(deadline)
 def receive_wire(self,deadline):
  msg=self.messages.get(timeout=max(.001,deadline-time.monotonic()))
  if msg is None:raise RuntimeError('appserver exited')
  if 'method' in msg and 'id' in msg:
   self.send({'id':msg['id'],'error':{'code':-32601,'message':'No native tools available'}})
   raise RuntimeError('Unexpected native tool request')
  return msg
 def call(self,method,params):
  self.seq+=1;ident=self.seq;self.send({'id':ident,'method':method,'params':params});deadline=time.monotonic()+90
  while True:
   msg=self.receive_wire(deadline)
   if msg.get('id')==ident:
    if 'error'in msg:raise RuntimeError(msg['error'])
    return msg['result']
   if msg.get('method') in ('item/completed','turn/completed','item/agentMessage/delta'):self.pending.append(msg)
 def close(self):
  if self.process.poll() is None:
   os.killpg(self.process.pid,signal.SIGTERM)
   try:self.process.wait(timeout=5)
   except subprocess.TimeoutExpired:os.killpg(self.process.pid,signal.SIGKILL);self.process.wait()
  self.errors.close();self.temp.cleanup()
original=subprocess.Popen
# Mount the immutable empty template before starting Codex, matching production.
def launch(args,**kwargs):
 root=pathlib.Path(kwargs['cwd']);ident=str(uuid.uuid4());path=root/('rollout-2026-12-05T00-00-00-'+ident+'.jsonl')
 meta={'id':ident,'session_id':ident,'timestamp':'2026-12-05T00:00:00Z','cwd':str(root),'originator':'garageaid_backend','cli_version':'0.171.0','source':'cli','model_provider':'openai','history_mode':'legacy','base_instructions':{'text':bench.RULES}}
 path.write_text(json.dumps({'timestamp':meta['timestamp'],'type':'session_meta','payload':meta})+'\n');path.chmod(0o600)
 args=list(args);idx=args.index('--');args[idx:idx]=['--ro-bind',str(path),str(path)]
 args+=['-c','thread_unload_delay_secs=0']
 return original(args,**kwargs)
class Prepared:
 def __init__(self,variant):self.client=Client();self.variant=variant;self.ids=set()
 def phase(self,provider,payload,image,model,effort):
  c=self.client;overall=time.monotonic();directory=tempfile.TemporaryDirectory(prefix='request-',dir=c.root)
  # Cold baseline includes the same fresh-thread RPC; prepared work occurs before input.
  question_start=time.monotonic() if self.variant=='cold' else None
  template=next(c.root.glob('rollout-*.jsonl'));original=template.read_bytes()
  started=time.monotonic()
  reply=c.call('thread/fork',{'threadId':'','path':str(template),'excludeTurns':True,'model':model,'ephemeral':True,'cwd':directory.name,'sandbox':'read-only','approvalPolicy':'never','baseInstructions':bench.RULES,'developerInstructions':'','serviceTier':'fast','config':{'project_doc_max_bytes':0}})
  thread_ms=round((time.monotonic()-started)*1000);tid=reply['thread']['id']
  assert reply['thread']['ephemeral'] is True and tid not in self.ids
  self.ids.add(tid)
  if self.variant=='prepared':time.sleep(1.5);question_start=time.monotonic()
  prepare_ms=round((question_start-overall)*1000)
  content=[{'type':'text','text':json.dumps(payload,ensure_ascii=False),'text_elements':[]}]
  if image:content.append({'type':'image','url':'data:image/jpeg;base64,'+base64.b64encode(bench.IMAGE).decode()})
  turn=c.call('turn/start',{'threadId':tid,'input':content,'effort':effort,'serviceTier':'fast','outputSchema':json.loads(bench.SCHEMA)})
  output='';first=None;deadline=question_start+90
  while True:
   msg=c.receive(deadline);params=msg.get('params',{})
   if params.get('threadId')!=tid:continue
   method=msg.get('method')
   if method=='item/agentMessage/delta':
    if first is None:first=round((time.monotonic()-question_start)*1000)
    output+=params.get('delta','')
   if method=='item/completed' and params.get('item',{}).get('type')=='agentMessage':output=params['item']['text']
   if method=='turn/completed':
    assert params['turn']['status']=='completed'
    break
  completed_ms=round((time.monotonic()-question_start)*1000);started=time.monotonic()
  c.call('thread/unsubscribe',{'threadId':tid});cleanup_ms=round((time.monotonic()-started)*1000)
  assert template.read_bytes()==original
  directory.cleanup()
  return json.loads(output),dict(ms=round((time.monotonic()-question_start)*1000),completed_ms=completed_ms,first_structured_delta_ms=first,preparation_ms=prepare_ms,thread_rpc_ms=thread_ms,cleanup_ms=cleanup_ms,full_wall_ms=round((time.monotonic()-overall)*1000),native_history_retained=False)
 def close(self):self.client.close()
def main():
 parser=argparse.ArgumentParser(description=__doc__)
 parser.add_argument('--live',action='store_true',help='Use existing Codex login/account allowance')
 parser.add_argument('--repeats',type=int,choices=range(1,11),default=3)
 parser.add_argument('--smoke',action='store_true',help='One text check per variant')
 options=parser.parse_args()
 if not options.live:parser.error('--live is required; this benchmark makes model requests')
 clients=[];all_ok=True
 subprocess.Popen=launch
 try:
  for variant in ['cold','prepared']:clients.append(Prepared(variant))
  for repeat in range(1 if options.smoke else options.repeats):
   for case in (['text'] if options.smoke else ['text','photo','negative']):
    for client in clients if repeat%2==0 else clients[::-1]:
     bench.phase=client.phase
     try:row=bench.trial('terra',case)
     except Exception as error:row={'ok':False,'case':case,'error_type':type(error).__name__,'error':str(error)}
     all_ok=all_ok and row['ok'];print(json.dumps(dict(repeat=repeat,variant=client.variant,**row),ensure_ascii=False),flush=True)
  if not options.smoke:
   for case in ['video_start','video_stop','context','isolation','search','delete']:
    for client in clients:
     bench.phase=client.phase
     try:row=bench.trial('terra',case)
     except Exception as error:row={'ok':False,'case':case,'error_type':type(error).__name__,'error':str(error)}
     all_ok=all_ok and row['ok'];print(json.dumps(dict(variant=client.variant,**row),ensure_ascii=False),flush=True)
 finally:
  for client in clients:client.close()
  subprocess.Popen=original
 return 0 if all_ok else 1
if __name__=='__main__':raise SystemExit(main())
