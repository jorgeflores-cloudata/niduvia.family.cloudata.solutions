/* Real HTTP + DOM integration, isolated temporary database; never production. */
const {spawn}=require('node:child_process');
const {mkdirSync,mkdtempSync,writeFileSync,rmSync}=require('node:fs');
const {tmpdir}=require('node:os');
const path=require('node:path');
const {randomBytes,createHash}=require('node:crypto');
const assert=require('node:assert/strict');
const {JSDOM,VirtualConsole}=require(process.env.NIDUVIA_JSDOM || '../.tools/web-test/node_modules/jsdom');
const root=path.resolve(__dirname,'..'),temp=mkdtempSync(path.join(tmpdir(),'niduvia-web-'));
const port=Number(process.env.NIDUVIA_TEST_PORT||8032),base=`http://127.0.0.1:${port}`,token=randomBytes(32).toString('hex');
const testPassword = ' ' + 'A-pilot-test-passphrase-'.repeat(7) + '9 ';
const env={...process.env,PYTHONPATH:path.join(root,'backend'),NIDUVIA_ENV:'development',NIDUVIA_DOWNLOADS_DIR:path.join(temp,'downloads'),NIDUVIA_DATABASE_URL:'sqlite:///'+path.join(temp,'db.sqlite').replaceAll('\\','/'),NIDUVIA_PUBLIC_URL:base+'/niduvia',NIDUVIA_AUTO_MIGRATE:'true',NIDUVIA_SETUP_TOKEN_HASH:createHash('sha256').update(token).digest('hex'),NIDUVIA_SETUP_TOKEN_EXPIRES:String(Date.now()/1000+300)};
const server=spawn(process.env.NIDUVIA_PYTHON||path.join(root,'.venv','Scripts','python.exe'),['-m','uvicorn','niduvia.main:create_app','--factory','--host','127.0.0.1','--port',String(port)],{cwd:root,env,stdio:['ignore','ignore','pipe']});
let serverErrors='',cookie='',dom;
server.stderr.on('data',b=>serverErrors+=b.toString());
async function wait(fn,label){for(let i=0;i<120;i++){try{const result=await fn();if(result)return result;}catch{}await new Promise(r=>setTimeout(r,100));}throw new Error('Timed out: '+label+'\n'+serverErrors.slice(-1000));}
async function request(url,options={}){const headers={...options.headers,Origin:base};if(cookie)headers.Cookie=cookie;const r=await fetch(new URL(url,base),{...options,headers});if(r.headers.get('set-cookie'))cookie=r.headers.get('set-cookie').split(';')[0];return r;}
const payload=(body)=>({method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
async function jsonRequest(url,options) {
  const response = await request('/niduvia/api'+url,options);
  assert.ok(response.ok, `${url}: ${response.status}`);
  return response.json();
}
function agentOptions(device,body) {
  const options = payload(body);
  options.headers.Authorization = 'Bearer '+device.device_token;
  return options;
}
async function enroll(childId,platform,name) {
  const {code} = await jsonRequest(`/children/${childId}/pairing-code`,payload({platform}));
  return jsonRequest('/devices/enroll',payload({code,platform,name,agent_version:'1.0.0',...(platform==='windows'&&{user_sid:'S-1-5-21-100-200-300-1001'})}));
}
function fill(name,value){const field=dom.window.document.querySelector(`dialog[open] [name="${name}"]`)||dom.window.document.querySelector(`[name="${name}"]`);assert.ok(field,'Field '+name);field.value=value;field.dispatchEvent(new dom.window.Event('input',{bubbles:true}));}
function click(selector){const target=dom.window.document.querySelector(selector);assert.ok(target,'Control '+selector);target.click();}
async function main(){
  await wait(async()=> (await fetch(base+'/healthz')).ok,'server');
  const vc=new VirtualConsole(),errors=[];vc.on('jsdomError',err=>errors.push(err.message));
  dom=await JSDOM.fromURL(base+'/niduvia/',{resources:'usable',runScripts:'dangerously',pretendToBeVisual:true,virtualConsole:vc,beforeParse(w){w.fetch=request;w.HTMLDialogElement.prototype.showModal=function(){this.open=true;};w.HTMLDialogElement.prototype.close=function(){this.open=false;};}});
  await wait(()=>dom.window.document.querySelector('[data-action=auth-setup]'),'login');
  assert.equal(dom.window.document.title,'Faro de Cloudata · Tu familia, en equilibrio');
  assert.equal(dom.window.document.querySelector('base').getAttribute('href'),'/niduvia/');
  assert.equal(dom.window.document.querySelector('.auth-brand').textContent,'FARO');
  assert.ok(dom.window.document.querySelector('meta[name=description]').content.startsWith('Faro de Cloudata.'));
  const manifest = await (await request('/niduvia/assets/manifest.webmanifest')).json();
  assert.equal(manifest.name,'Faro de Cloudata');
  assert.equal(manifest.short_name,'Faro');
  assert.equal(manifest.start_url,'/niduvia/');
  assert.equal(manifest.scope,'/niduvia/');
  assert.equal(manifest.theme_color,'#3157d5');
  click('[data-action=auth-setup]');fill('name','Prueba DOM');fill('family_name','Familia de prueba');fill('email','dom-test@example.com');fill('password',testPassword);fill('token',token);
  assert.equal(dom.window.document.querySelector('[name=password]').maxLength,256);
  click('form[data-form=auth] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('Hola'),'setup login');
  assert.equal(dom.window.document.querySelector('.brand span').textContent,'FAROde Cloudata');
  assert.ok(dom.window.document.querySelector('.footer').textContent.includes('Faro de Cloudata'));
  assert.ok(dom.window.document.querySelector('#navigation').textContent.includes('Instalar Faro'));
  click('[data-action=add-child]');fill('name','Perfil de prueba');fill('age','10');click('form[data-form=child] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('.profile-card'),'new profile');
  click('[data-action=edit-rules]');await wait(()=>dom.window.document.querySelector('[data-form=policy]'),'policy page');
  fill('daily_limit_minutes','90');fill('blocked_domains','blocked.example');click('form[data-form=policy] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('#toast')?.textContent.includes('guardados'),'save policy');
  const children=await (await request('/niduvia/api/children')).json();assert.equal(children[0].policy.daily_limit_minutes,90);assert.ok(children[0].policy.blocked_domains.includes('blocked.example'));
  const other=await (await request('/niduvia/api/children',payload({name:'Segundo perfil',age:12,avatar_color:'#287a4b'}))).json();
  await dom.window.eval('refresh()');await dom.window.eval('render()');
  dom.window.fetch=async(url,opts)=>{if(String(url).endsWith(`/children/${children[0].id}/policy`))await new Promise(r=>setTimeout(r,250));return request(url,opts);};
  click(`[data-action="select-child"][data-id="${children[0].id}"]`);click(`[data-action="select-child"][data-id="${other.id}"]`);
  await new Promise(r=>setTimeout(r,500));
  assert.equal(dom.window.document.querySelector('[data-form="policy"]').dataset.id,other.id,'late policy response must not replace the selected profile');
  assert.equal(dom.window.document.querySelector('[name="daily_limit_minutes"]').value,'120');
  let releaseSave;
  const saveGate = new Promise(resolve=>{releaseSave=resolve;});
  dom.window.fetch=async(url,opts)=>{
    const response = await request(url,opts);
    if(opts?.method==='PUT') await saveGate;
    return response;
  };
  fill('daily_limit_minutes','37');
  dom.window.document.querySelector('[name="location_enabled"]').checked=true;
  click('form[data-form=policy] button[type=submit]');
  await wait(async()=>(await jsonRequest(`/children/${other.id}/policy`)).daily_limit_minutes===37,'second policy saved');
  click(`[data-action="select-child"][data-id="${children[0].id}"]`);
  await wait(()=>dom.window.document.querySelector('[data-form="policy"]')?.dataset.id===children[0].id,'first profile after save');
  releaseSave();
  await new Promise(resolve=>setTimeout(resolve,200));
  assert.equal(dom.window.document.querySelector('[name="daily_limit_minutes"]').value,'90','late save must not replace another profile');
  dom.window.fetch=request;
  click('[data-action=pair]');click('form[data-form=pair] button[type=submit]');
  const code=await wait(()=>dom.window.document.querySelector('.pair-code')?.textContent,'pairing');
  const enrolled=await jsonRequest('/devices/enroll',payload({code,platform:'windows',name:'Windows prueba',agent_version:'1.0.0',user_sid:'S-1-5-21-100-200-300-1001'}));assert.ok(enrolled.device_token);
  const reused=await request('/niduvia/api/devices/enroll',payload({code,platform:'windows',name:'No permitido',agent_version:'1.0.0'}));assert.equal(reused.status,403);
  click('[data-action=close-modal]');dom.window.location.hash='/devices';await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('equipo'),'devices route');
  assert.ok(dom.window.document.querySelector('#main').textContent.includes('Windows prueba'));
  const now = new Date().toISOString();
  await jsonRequest('/agent/heartbeat',agentOptions(enrolled,{agent_version:'1.0.0',applied_policy_version:enrolled.policy.version,permissions:{service:true,foreground_monitor:true}}));
  await jsonRequest('/agent/events',agentOptions(enrolled,{events:[{event_id:'browser-smoke-usage',type:'usage',occurred_at:now,app_name:'notepad.exe',duration_seconds:120}]}));
  const timeRequest = await jsonRequest('/agent/requests',agentOptions(enrolled,{type:'extra_time',minutes:15,reason:'Terminar tarea'}));
  await dom.window.eval('refresh()');
  dom.window.location.hash='/requests';
  await wait(()=>dom.window.document.querySelector('[data-action=approve]'),'time request');
  click(`[data-action="approve"][data-id="${timeRequest.id}"]`);
  await wait(()=>dom.window.document.querySelector('#main').textContent.includes('Aprobada'),'approval');
  dom.window.location.hash='/activity';
  await wait(()=>dom.window.document.querySelector('#main').textContent.includes('notepad.exe'),'usage report');

  await enroll(other.id,'android','Primer teléfono');
  const phone = await enroll(other.id,'android','Teléfono con ubicación');
  await jsonRequest('/agent/heartbeat',agentOptions(phone,{agent_version:'1.0.0',applied_policy_version:phone.policy.version,permissions:{location:true,usage_access:true,accessibility:true}}));
  await jsonRequest('/agent/events',agentOptions(phone,{events:[{event_id:'browser-smoke-location',type:'location',occurred_at:now,latitude:-12.04,longitude:-77.04}]}));
  dom.window.location.hash='/places';
  await wait(()=>dom.window.document.querySelector('#main a[href*="openstreetmap.org"]'),'location from the reporting Android');
  assert.ok(dom.window.document.querySelector('#main').textContent.includes('Teléfono con ubicación'));
  click('[data-action=add-zone]');
  fill('name','Zona escolar');fill('child_id',other.id);fill('latitude','-12.04');fill('longitude','-77.04');
  click('form[data-form=zone] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('#main').textContent.includes('Zona escolar'),'zone saved');
  click('[data-action=delete-zone]');click('[data-action=confirm-delete-zone]');
  await wait(()=>!dom.window.document.querySelector('#main').textContent.includes('Zona escolar'),'zone deleted');

  await jsonRequest('/agent/events',agentOptions(phone,{events:[{event_id:'browser-smoke-help',type:'sos',occurred_at:now}]}));
  const deniedRequest = await jsonRequest('/agent/requests',agentOptions(enrolled,{type:'extra_time',minutes:10,reason:'Otra solicitud'}));
  dom.window.location.hash='/requests';
  await wait(()=>dom.window.document.querySelector(`[data-action="deny"][data-id="${deniedRequest.id}"]`),'second request');
  click(`[data-action="deny"][data-id="${deniedRequest.id}"]`);
  await wait(()=>dom.window.document.querySelector('#main').textContent.includes('No aprobada'),'request denied');
  const unread = await wait(()=>dom.window.document.querySelector('[data-action=read-alert]'),'unread alert');
  const readAction = `[data-action="read-alert"][data-id="${unread.dataset.id}"]`;
  click(readAction);
  await wait(()=>!dom.window.document.querySelector(readAction),'alert marked read');
  dom.window.location.hash='/devices';
  await wait(()=>dom.window.document.querySelector(`[data-action="revoke"][data-id="${phone.device_id}"]`),'device revocation action');
  click(`[data-action="revoke"][data-id="${phone.device_id}"]`);click('[data-action=confirm-revoke]');
  await wait(()=>!dom.window.document.querySelector('#main').textContent.includes('Teléfono con ubicación'),'device removed from the active list');

  dom.window.location.hash='/downloads';await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('Tres pasos'),'downloads');assert.equal(dom.window.document.querySelectorAll('a[href$=".exe"],a[href$=".apk"]').length,0,'missing downloads are not invented');
  const downloadsDir = env.NIDUVIA_DOWNLOADS_DIR;
  mkdirSync(downloadsDir);
  const installers = [
    {filename:'Faro-Setup-1.0.4-win-x64.exe',platform:'windows',version:'1.0.4'},
    {filename:'Faro-1.0.3-android-pilot.apk',platform:'android',version:'1.0.3'},
  ];
  for (const installer of installers) {
    const payload = Buffer.from(`temporary fixture for ${installer.platform}`);
    writeFileSync(path.join(downloadsDir,installer.filename),payload);
    installer.sha256 = createHash('sha256').update(payload).digest('hex');
  }
  writeFileSync(path.join(downloadsDir,'manifest.json'),JSON.stringify({artifacts:installers}));
  await dom.window.eval('route()');
  for (const {filename,version} of installers) {
    const link = dom.window.document.querySelector(`a[href$="${filename}"]`);
    assert.ok(link?.textContent.includes(version));
    const url = new URL(link.href);
    assert.equal(url.pathname,`/niduvia/downloads/${filename}`);
    const response = await request(url.pathname);
    assert.ok(response.ok);
    assert.ok(response.headers.get('content-disposition').includes(`filename="${filename}"`));
  }
  assert.ok(dom.window.document.querySelector('#main').textContent.includes('Instala Faro'));

  dom.window.location.hash='/account';
  await wait(()=>dom.window.document.querySelector('[data-action=logout]'),'account settings');
  click('[data-action=logout]');
  await wait(()=>dom.window.document.querySelector('form[data-mode=login]'),'logout');
  assert.equal(dom.window.document.querySelector('#main').textContent,'');
  assert.equal((await request('/niduvia/api/dashboard')).status,401);
  fill('email','dom-test@example.com');fill('password',testPassword);click('form[data-mode=login] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('#main').textContent.includes('dom-test@example.com'),'login with the original long password');
  assert.equal(errors.filter(x=>!x.includes('Could not parse CSS')).length,0,errors.join('\n'));
  console.log('PASS web: Faro branding, compatible URLs, accounts, profiles, policies, delayed edits, pairing, usage, requests, location, zones and verified downloads');
}
main().catch(err=>{console.error(err);process.exitCode=1;}).finally(async()=>{dom?.window.close();server.kill();await new Promise(r=>setTimeout(r,300));const resolved=path.resolve(temp);if(resolved.startsWith(path.resolve(tmpdir())+path.sep)&&path.basename(resolved).startsWith('niduvia-web-')){try{rmSync(resolved,{recursive:true,force:true});}catch{}}});
