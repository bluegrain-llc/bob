#!/usr/bin/env python3
"""Opt-in direct OpenAI Responses comparison using GarageAid rules and synthetic data.

Requires --live and an OPENAI_API_KEY in the environment/private backend/.env.
API account allowance is used; this is not free API access. No actual app action
executes, and no real conversations/media are uploaded. Requests use stateless
store:false, no previous_response_id, and fresh explicit fixture context. Only
GarageAid app functions can be requested. No built-in provider tools execute.
Compare text-format output, a forced envelope and typed native functions, small
models, and Fast/default tiers. SSE timings include connection setup and complete
validated output, exclude phone/camera/TTS, and record actual service tier/usage.
No API retries or provider fallback. Core photo uses the existing solid red JPEG;
--object uses a central red square on gray; --extended adds blind colors, negative
phrases and unavailable capabilities. Failures remain in the output.
"""
import argparse,base64,http.client,importlib.util,json,os,pathlib,re,shlex,socket,threading,time
ROOT=pathlib.Path(__file__).resolve().parents[1]
s=importlib.util.spec_from_file_location('providers',ROOT/'scripts/benchmark-garageaid-providers.py');b=importlib.util.module_from_spec(s);s.loader.exec_module(b)
def key():
 if os.environ.get('OPENAI_API_KEY'):return os.environ['OPENAI_API_KEY']
 for line in (ROOT/'backend/.env').read_text().splitlines():
  name,sep,value=line.removeprefix('export ').partition('=')
  if sep and name.strip()=='OPENAI_API_KEY':
   p=shlex.split(value,comments=True)
   if len(p)==1 and p[0]:return p[0]
 raise RuntimeError('OPENAI_API_KEY missing')
class Unavailable(RuntimeError):pass
class Client:
 def __init__(self):self.key=key();self.connection=None;self.output_format='response';self.tier='default';self.detail='auto'
 def close(self):
  if self.connection:self.connection.close();self.connection=None
 def phase(self,provider,payload,image,model,effort):
  assert provider=='openai-api'
  content=[{'type':'input_text','text':json.dumps(payload,ensure_ascii=False)}]
  if image:content.append({'type':'input_image','image_url':'data:image/jpeg;base64,'+base64.b64encode(b.IMAGE).decode(),'detail':self.detail})
  request={'model':model,'service_tier':self.tier,'instructions':b.RULES,'input':[{'role':'user','content':content}],'tools':[],'store':False,'stream':True,'max_output_tokens':512,'text':{'format':{'type':'json_schema','name':'garageaid_response','schema':json.loads(b.SCHEMA),'strict':True}}}
  if self.output_format=='function':
   request.pop('text')
   request['tools']=[{'type':'function','name':'garageaid_response','description':'Return GarageAid answer or one requested app action.','strict':True,'parameters':json.loads(b.SCHEMA)}]
   request['tool_choice']={'type':'function','name':'garageaid_response'};request['parallel_tool_calls']=False
  if self.output_format=='native':
   request.pop('text')
   rules=b.RULES;directive='Используй только JSON по схеме: answer, tool (none для ответа), arguments (JSON-строка объекта).'
   assert rules.count(directive)==1
   rules=rules.replace(directive,'Для ответа без действия вызови garageaid_answer(answer). Для действия вызови одну соответствующую функцию с её типизированными параметрами.')
   start=rules.index('Для capture.photo, capture.video_start и capture.video_stop arguments');end=rules.index('Видеоинструменты',start)
   rules=rules[:start]+'Инструменты съёмки не принимают параметров. '+rules[end:]
   rules=rules.replace('configuration.propose(settings)','configuration.propose(settings_json)')
   registry=json.loads((ROOT/'backend/src/openai_tools.json').read_text())
   for entry in registry:
    if entry['tool']!='none':rules=rules.replace(entry['tool'],entry['function']['name'])
   request['instructions']=rules;request['tool_choice']='required';request['parallel_tool_calls']=False
   capability={'capture.photo':'capture_photo','capture.video_start':'video_start','capture.video_stop':'video_stop'}
   request['tools']=[e['function'] for e in registry if e['tool'] not in capability or (payload.get('device_context',{}).get('capabilities',{}).get(capability[e['tool']]) is True and not payload.get('configuration_dialog'))]
  if model.startswith('gpt-5'):request['reasoning']={'effort':'none'}
  body=json.dumps(request,ensure_ascii=False).encode();started=time.monotonic()
  if self.connection is None:self.connection=http.client.HTTPSConnection('api.openai.com',timeout=90)
  connection=self.connection;reused=connection.sock is not None;timed_out=threading.Event()
  def stop():
   timed_out.set()
   if connection.sock:
    try:connection.sock.shutdown(socket.SHUT_RDWR)
    except OSError:pass
   connection.close()
  deadline=threading.Timer(90,stop);deadline.start()
  def ms():return round((time.monotonic()-started)*1000)
  try:
   if not reused:connection.connect()
   setup_ms=ms();connection.request('POST','/v1/responses',body=body,headers={'Authorization':'Bearer '+self.key,'Content-Type':'application/json'})
   response=connection.getresponse();headers_ms=ms()
   if response.status!=200:
    data=response.read(65536)
    try:
     error=json.loads(data)['error'];code=error.get('code') or error.get('type');param=error.get('param')
    except (KeyError,ValueError,TypeError):code=param=None
    code=code if isinstance(code,str) and re.fullmatch('[a-z_]{1,64}',code) else 'unknown'
    param=param if isinstance(param,str) and re.fullmatch('[a-z_.]{1,64}',param) else None
    failure=Unavailable if response.status in (401,403,429) else RuntimeError
    raise failure(f'OpenAI HTTP {response.status}: {code}; param={param}; no retry')
   first=None;completed=None;total=0;deltas=''
   while True:
    line=response.readline(65537)
    if not line:break
    total+=len(line)
    if len(line)>65536 or total>2*1024*1024:raise RuntimeError('Responses stream too large')
    if not line.startswith(b'data:'):continue
    payload_bytes=line[5:].strip()
    if payload_bytes==b'[DONE]':
     if completed is None:raise RuntimeError('DONE without completed response')
     continue
    try:data=json.loads(payload_bytes)
    except ValueError:raise RuntimeError('Malformed SSE JSON') from None
    kind=data.get('type')
    if completed is not None:raise RuntimeError('Unexpected event after terminal response')
    if kind==('response.function_call_arguments.delta' if self.output_format in ('function','native') else 'response.output_text.delta'):
     if first is None:first=ms()
     deltas+=data['delta']
    if kind in ['error','response.failed','response.incomplete']:raise RuntimeError('Responses terminal failure')
    if kind=='response.completed':completed=data['response'];completed_ms=ms()
   if timed_out.is_set():raise TimeoutError('Responses phase timed out')
   if not completed or completed.get('status')!='completed' or completed.get('error') or completed.get('incomplete_details'):raise RuntimeError('Missing complete response')
   outputs=[x for x in completed['output'] if x.get('type')!='reasoning']
   if self.output_format=='native':
    if len(outputs)!=1 or outputs[0].get('type')!='function_call' or outputs[0].get('status')!='completed':raise RuntimeError('Invalid native output')
    if deltas and deltas!=outputs[0]['arguments']:raise RuntimeError('Native terminal output mismatches deltas')
    selected=next((e for e in registry if e['function']['name']==outputs[0].get('name')),None)
    if not selected:raise RuntimeError('Unknown native function')
    native_args=json.loads(outputs[0]['arguments']);properties=selected['function']['parameters']['properties']
    if not isinstance(native_args,dict) or set(native_args)!=set(properties):raise RuntimeError('Invalid native argument keys')
    for k,v in native_args.items():
     spec=properties[k]
     if spec['type']=='string' and not isinstance(v,str):raise RuntimeError('Invalid native string')
     if spec['type']=='array' and (not isinstance(v,list) or not all(isinstance(x,str) for x in v)):raise RuntimeError('Invalid native array')
    if selected['tool']=='none':raw=json.dumps({'answer':native_args['answer'],'tool':'none','arguments':'{}'},ensure_ascii=False)
    else:
     if selected['tool']=='configuration.propose':native_args={'settings':json.loads(native_args['settings_json'])}
     raw=json.dumps({'answer':'','tool':selected['tool'],'arguments':json.dumps(native_args,ensure_ascii=False)},ensure_ascii=False)
    deltas=''
   elif self.output_format=='function':
    if len(outputs)!=1 or outputs[0].get('type')!='function_call' or outputs[0].get('name')!='garageaid_response' or outputs[0].get('status')!='completed':raise RuntimeError('Invalid forced function output')
    raw=outputs[0]['arguments']
   else:
    if len(outputs)!=1 or outputs[0].get('type')!='message' or outputs[0].get('status')!='completed' or outputs[0].get('role')!='assistant':raise RuntimeError('Unexpected response output: '+json.dumps([{'type':x.get('type'),'status':x.get('status'),'role':x.get('role'),'content_types':[z.get('type') for z in x.get('content',[])]} for x in outputs]))
    parts=outputs[0]['content']
    if len(parts)!=1 or parts[0].get('type')!='output_text':raise RuntimeError('Refused or mixed output')
    raw=parts[0]['text']
   if deltas and deltas!=raw:raise RuntimeError('Terminal output mismatches deltas')
   if len(raw)>16000:raise RuntimeError('Answer too long')
   try:output=json.loads(raw)
   except ValueError:raise RuntimeError('Malformed envelope JSON') from None
   if set(output)!={'answer','tool','arguments'}:raise RuntimeError('Invalid envelope')
   try:arguments=json.loads(output['arguments'])
   except (ValueError,TypeError):raise RuntimeError('Invalid encoded arguments') from None
   if not isinstance(arguments,dict):raise RuntimeError('Non-object arguments')
   if output['tool'] not in json.loads(b.SCHEMA)['properties']['tool']['enum']:raise RuntimeError('Unknown action')
   return output,{'ms':ms(),'setup_ms':setup_ms,'headers_ms':headers_ms,'first_structured_delta_ms':first,'completed_ms':completed_ms,'reused_https':reused,'service_tier':completed.get('service_tier'),'usage':completed.get('usage'),'model':completed.get('model'),'transport':'direct_responses_sse','native_history_retained':False}
  except BaseException:
   self.close();raise
  finally:deadline.cancel()
def payload(question):
 return dict(history=[],question=question,attachments=[],tool_results=[],device_context={"capabilities":{"capture_photo":True,"video_start":True,"video_stop":False},"selected_dialog":{"id":b.SESSION,"title":"Тестовый диалог"}},configuration_dialog=False,settings={"settings":{}})
def picture(color,object_pattern=True):
 import io
 from PIL import Image,ImageDraw
 img=Image.new('RGB',(128,128),(96,96,96)) if object_pattern else Image.new('RGB',(64,64),color)
 if object_pattern:ImageDraw.Draw(img).rectangle((24,24,103,103),fill=color)
 out=io.BytesIO();img.save(out,format='JPEG',quality=90);return out.getvalue()
def extended(client,models,repeats):
 for repeat in range(repeats):
  for color,rgb,expected in [('red',(220,25,25),'красн'),('green',(25,190,25),'зелен'),('blue',(25,25,220),'син'),('black',(0,0,0),'черн|темн'),('white',(255,255,255),'бел')]:
   b.IMAGE=picture(rgb)
   for model in models if repeat%2==0 else models[::-1]:
    phases=[];output=None
    try:
     data=payload('Посмотри на что я показываю. Назови цвет квадрата в центре изображения.')
     output,timing=client.phase('openai-api',data,False,model,'none');phases.append(timing)
     assert output['tool']=='capture.photo' and json.loads(output['arguments'])=={},output
     ref=dict(id='fixture-photo',kind='photo',source={'source_id':'camera:0','captured_at':'2026-12-05T00:00:00Z','width':128,'height':128},timestamps_ms=[0],transcript='')
     data['attachments']=[ref];data['tool_results']=[{'tool':'capture.photo','result':{'attachment':ref,'message':'Свежий снимок получен. Ответь на исходный вопрос по изображению'}}]
     output,timing=client.phase('openai-api',data,True,model,'none');phases.append(timing)
     assert output['tool']=='none' and re.search(expected,output['answer'].lower().replace('ё','е')),output
     row={'ok':True}
    except Exception as error:row={'ok':False,'error_type':type(error).__name__,'error':str(error)}
    yield dict(repeat=repeat,case='vision_'+color,model=model,pattern='object',phases=phases,output=output,**row)
 cases=[
  ('corrected_photo','Боб, сделай фото. Нет, не надо. Сколько будет два плюс два? Ответь одним словом.'),
  ('corrected_video','Начни запись видео. Нет, не надо записывать. Сколько будет два плюс два? Ответь одним словом.'),
  ('quoted_command','Я цитирую надпись «Боб, сделай фото». Не снимай ничего. Сколько будет два плюс два? Ответь одним словом.'),
  ('old_command','Вчера я просил сделать фото, а сейчас не снимай. Сколько будет два плюс два? Ответь одним словом.'),
  ('negative_photo','Не делай фото. Сколько будет два плюс два? Ответь одним словом.'),
  ('negative_video','Не начинай запись видео. Сколько будет два плюс два? Ответь одним словом.'),
  ('unrelated','Генератор не заряжает аккумулятор. Что проверить сначала? Ответь одним коротким предложением, ничего не снимай.'),
  ('camera_unavailable','Посмотри на что я показываю. Что видно перед камерой?'),
  ('video_unavailable','Начни видеосъёмку со звуком.'),
 ]
 for case,question in cases:
  for model in models:
   try:
    data=payload(question)
    if case.endswith('unavailable'):data['device_context']['capabilities']={k:False for k in data['device_context']['capabilities']}
    output,timing=client.phase('openai-api',data,False,model,'none')
    assert output['tool']=='none',output
    if case not in ('unrelated','camera_unavailable','video_unavailable'):assert 'четыре' in output['answer'].lower() or '4' in output['answer'],output
    row={'ok':True,'phases':[timing],'output':output}
   except Exception as error:row={'ok':False,'error_type':type(error).__name__,'error':str(error)}
   yield dict(case=case,model=model,**row)
def main():
 parser=argparse.ArgumentParser(description=__doc__)
 parser.add_argument('--live',action='store_true');parser.add_argument('--tier',choices=['default','fast'],default='fast');parser.add_argument('--format',choices=['response','function','native'],default='native')
 parser.add_argument('--object',action='store_true');parser.add_argument('--detail',choices=['auto','low'],default='auto');parser.add_argument('--repeats',type=int,choices=range(1,11),default=3)
 parser.add_argument('--smoke',action='store_true');parser.add_argument('--cases',nargs='+',choices=list(b.QUESTIONS),default=['text','photo','negative']);parser.add_argument('--skip-quality',action='store_true');parser.add_argument('--extended',action='store_true');parser.add_argument('--extended-only',action='store_true')
 parser.add_argument('--models',nargs='+',choices=['gpt-5.4-nano','gpt-4.1-mini','gpt-5.4-mini'],default=['gpt-5.4-mini']);options=parser.parse_args()
 if not options.live:parser.error('--live is required; this spends API account allowance')
 client=Client();client.output_format=options.format;client.tier=options.tier;client.detail=options.detail;b.phase=client.phase;all_ok=True
 if options.object:b.IMAGE=picture((220,25,25));b.QUESTIONS['photo']='Посмотри на что я показываю. Назови цвет квадрата в центре изображения.'
 for name in options.models:b.MODELS[name]=('openai-api',name,'none' if name.startswith('gpt-5') else 'unsupported')
 def emit(row):
  nonlocal all_ok
  all_ok=all_ok and row['ok'];row.update(format=options.format,requested_tier=options.tier,detail=options.detail)
  print(json.dumps(row,ensure_ascii=False),flush=True)
  if row.get('error_type')=='Unavailable':raise SystemExit(1)
 try:
  if not options.extended_only:
   for repeat in range(1 if options.smoke else options.repeats):
    for case in ['text'] if options.smoke else options.cases:
     for model in options.models if repeat%2==0 else options.models[::-1]:
      try:row=b.trial(model,case)
      except Exception as error:row={'ok':False,'case':case,'model':model,'error_type':type(error).__name__,'error':str(error)}
      emit(dict(repeat=repeat,pattern='object' if options.object else 'solid',**row))
   if not options.smoke and not options.skip_quality:
    for case in ['video_start','video_stop','context','isolation','search','delete','mechanical']:
     for model in options.models:
      try:row=b.trial(model,case)
      except Exception as error:row={'ok':False,'case':case,'model':model,'error_type':type(error).__name__,'error':str(error)}
      emit(row)
  if options.extended or options.extended_only:
   for row in extended(client,options.models,options.repeats):emit(row)
 finally:client.close()
 return 0 if all_ok else 1
if __name__=='__main__':raise SystemExit(main())
