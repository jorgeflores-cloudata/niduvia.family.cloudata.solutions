/* Real HTTP + DOM integration, isolated temporary database; never production. */
const {spawn}=require('node:child_process');
const {mkdtempSync,readFileSync,rmSync}=require('node:fs');
const {tmpdir}=require('node:os');
const path=require('node:path');
const {randomBytes,createHash}=require('node:crypto');
const assert=require('node:assert/strict');
const {JSDOM,VirtualConsole}=require(process.env.NIDUVIA_JSDOM || '../.tools/web-test/node_modules/jsdom');
const root=path.resolve(__dirname,'..'),temp=mkdtempSync(path.join(tmpdir(),'niduvia-web-'));
const port=Number(process.env.NIDUVIA_TEST_PORT||8032),base=`http://127.0.0.1:${port}`,token=randomBytes(32).toString('hex');
const env={...process.env,PYTHONPATH:path.join(root,'backend'),NIDUVIA_ENV:'development',NIDUVIA_DOWNLOADS_DIR:path.join(temp,'downloads'),NIDUVIA_DATABASE_URL:'sqlite:///'+path.join(temp,'db.sqlite').replaceAll('\\','/'),NIDUVIA_PUBLIC_URL:base+'/niduvia',NIDUVIA_AUTO_MIGRATE:'true',NIDUVIA_SETUP_TOKEN_HASH:createHash('sha256').update(token).digest('hex'),NIDUVIA_SETUP_TOKEN_EXPIRES:String(Date.now()/1000+300)};
const server=spawn(process.env.NIDUVIA_PYTHON||path.join(root,'.venv','Scripts','python.exe'),['-m','uvicorn','niduvia.main:create_app','--factory','--host','127.0.0.1','--port',String(port)],{cwd:root,env,stdio:['ignore','ignore','pipe']});
let serverErrors='',cookie='',dom;
server.stderr.on('data',b=>serverErrors+=b.toString());
async function wait(fn,label){for(let i=0;i<120;i++){try{const result=await fn();if(result)return result;}catch{}await new Promise(r=>setTimeout(r,100));}throw new Error('Timed out: '+label+'\n'+serverErrors.slice(-1000));}
async function request(url,options={}){const headers={...options.headers,Origin:base};if(cookie)headers.Cookie=cookie;const r=await fetch(new URL(url,base),{...options,headers});if(r.headers.get('set-cookie'))cookie=r.headers.get('set-cookie').split(';')[0];return r;}
const payload=(body)=>({method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});
function fill(name,value){const field=dom.window.document.querySelector(`dialog[open] [name="${name}"]`)||dom.window.document.querySelector(`[name="${name}"]`);assert.ok(field,'Field '+name);field.value=value;field.dispatchEvent(new dom.window.Event('input',{bubbles:true}));}
function click(selector){const target=dom.window.document.querySelector(selector);assert.ok(target,'Control '+selector);target.click();}
async function main(){
  await wait(async()=> (await fetch(base+'/healthz')).ok,'server');
  const vc=new VirtualConsole(),errors=[];vc.on('jsdomError',err=>errors.push(err.message));
  dom=await JSDOM.fromURL(base+'/niduvia/',{resources:'usable',runScripts:'dangerously',pretendToBeVisual:true,virtualConsole:vc,beforeParse(w){w.fetch=request;w.HTMLDialogElement.prototype.showModal=function(){this.open=true;};w.HTMLDialogElement.prototype.close=function(){this.open=false;};}});
  await wait(()=>dom.window.document.querySelector('[data-action=auth-setup]'),'login');
  click('[data-action=auth-setup]');fill('name','Prueba DOM');fill('family_name','Familia de prueba');fill('email','dom-test@example.com');fill('password','A-test-password-123!');fill('token',token);
  click('form[data-form=auth] button[type=submit]');
  await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('Hola'),'setup login');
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
  dom.window.fetch=request;
  click('[data-action=pair]');click('form[data-form=pair] button[type=submit]');
  const code=await wait(()=>dom.window.document.querySelector('.pair-code')?.textContent,'pairing');
  const enrolled=await (await request('/niduvia/api/devices/enroll',payload({code,platform:'windows',name:'Windows prueba',agent_version:'1.0.0',user_sid:'S-1-5-21-test'}))).json();assert.ok(enrolled.device_token);
  const reused=await request('/niduvia/api/devices/enroll',payload({code,platform:'windows',name:'No permitido',agent_version:'1.0.0'}));assert.equal(reused.status,403);
  click('[data-action=close-modal]');dom.window.location.hash='/devices';await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('equipo'),'devices route');
  // Reload device data via the normal page entry to verify real enrollment is shown.
  await dom.window.eval('refresh();');await dom.window.eval('render();');assert.ok(dom.window.document.querySelector('#main').textContent.includes('Windows prueba'));
  dom.window.location.hash='/downloads';await wait(()=>dom.window.document.querySelector('#main h1')?.textContent.includes('Tres pasos'),'downloads');assert.equal(dom.window.document.querySelectorAll('a[href$=".exe"],a[href$=".apk"]').length,0,'missing downloads are not invented');
  assert.equal(errors.filter(x=>!x.includes('Could not parse CSS')).length,0,errors.join('\n'));
  console.log('PASS web: setup, authentication, profiles, policy, profile-switch race, pairing, reuse denied, device display, honest downloads');
}
main().catch(err=>{console.error(err);process.exitCode=1;}).finally(async()=>{dom?.window.close();server.kill();await new Promise(r=>setTimeout(r,300));const resolved=path.resolve(temp);if(resolved.startsWith(path.resolve(tmpdir())+path.sep)&&path.basename(resolved).startsWith('niduvia-web-')){try{rmSync(resolved,{recursive:true,force:true});}catch{}}});
