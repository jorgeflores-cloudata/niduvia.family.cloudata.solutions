'use strict';
const API = '/niduvia/api';
const $ = (q, root = document) => root.querySelector(q);
const $$ = (q, root = document) => [...root.querySelectorAll(q)];
const e = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const paths = {
  home:'M3 10l9-7 9 7v10a1 1 0 0 1-1 1h-5v-7H9v7H4a1 1 0 0 1-1-1z',
  users:'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M16 3a4 4 0 0 1 0 8M22 21v-2a4 4 0 0 0-3-3.87M13 7a4 4 0 1 1-8 0 4 4 0 0 1 8 0z',
  chart:'M3 3v18h18M7 14v3M12 9v8M17 5v12',
  shield:'M12 22s8-4 8-11V5l-8-3-8 3v6c0 7 8 11 8 11zM8 12l3 3 5-6',
  pin:'M20 10c0 6-8 12-8 12S4 16 4 10a8 8 0 1 1 16 0zM15 10a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
  message:'M21 11.5a8.4 8.4 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.4 8.4 0 0 1-3.8-.9L3 21l1.9-5.7a8.4 8.4 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.4 8.4 0 0 1 3.8-.9h.5a8.5 8.5 0 0 1 8 8z',
  device:'M3 4h18v12H3zM8 21h8M12 16v5',
  download:'M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3',
  clock:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0zM12 6v6l4 2',
  bell:'M18 8a6 6 0 0 0-12 0c0 7-3 7-3 9h18c0-2-3-2-3-9M10 21h4',
  plus:'M12 5v14M5 12h14',check:'M5 12l4 4L19 6',
  globe:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0zM2 12h20M12 2a18 18 0 0 1 0 20 18 18 0 0 1 0-20z',
  info:'M22 12a10 10 0 1 1-20 0 10 10 0 0 1 20 0zM12 11v6M12 7h.01',
  windows:'M3 4l8-1v8H3zM13 3l8-1v9h-8zM3 13h8v8l-8-1zM13 13h8v9l-8-1z',
  android:'M6 7h12v11H6zM8 4l-1-2M16 4l1-2M6 7a6 6 0 0 1 12 0M3 8v7M21 8v7M9 18v4M15 18v4',
  logout:'M9 21H4V3h5M16 17l5-5-5-5M21 12H9',
  leaf:'M20 3C8 2 2 8 5 16c8 6 16-1 15-13zM5 20L16 9',
  pause:'M8 4v16M16 4v16',trash:'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7M14 10v7'
};
const icon = (name, cls='') => `<svg class="${e(cls)}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${paths[name] || paths.shield}"/></svg>`;
const navigation=[['overview','Mi familia','home'],['profiles','Perfiles','users'],['activity','Actividad','chart'],['rules','Reglas y límites','shield'],['places','Ubicación','pin'],['requests','Solicitudes','message'],['devices','Dispositivos','device'],['downloads','Instalar Niduvia','download']];
const S={user:null,family:null,children:[],devices:[],alerts:[],requests:[],geofences:[],reports:null,downloads:null,config:{},selected:null,route:'overview',policy:null,refreshing:false};
let setupToken='';
let sessionEpoch=0, routeGeneration=0, refreshGeneration=0, authPending=false;
if(location.hash.startsWith('#setup=')){try{setupToken=decodeURIComponent(location.hash.slice(7));}catch{setupToken='';}history.replaceState(null,'',location.pathname);}
function minutes(seconds){const m=Math.max(0,Math.floor((Number(seconds)||0)/60));return m>=60?`${Math.floor(m/60)} h${m%60?' '+m%60+' min':''}`:`${m} min`;}
function elapsed(date){if(!date)return 'Sin conexión todavía';const t=Date.now()-new Date(date).getTime();if(t<90000)return 'Hace un momento';if(t<3600000)return `Hace ${Math.floor(t/60000)} min`;if(t<86400000)return `Hace ${Math.floor(t/3600000)} h`;return new Date(date).toLocaleDateString('es-PE');}
function dateLabel(date){return new Date(date).toLocaleString('es-PE',{dateStyle:'short',timeStyle:'short'});}
function child(id){return S.children.find(c=>c.id===id);}
function initials(name){return String(name||'N').split(/\s+/).filter(Boolean).slice(0,2).map(x=>x[0]).join('').toUpperCase();}
function avatar(c,large=false){const color=/^#[0-9a-f]{6}$/i.test(c.avatar_color||'')?c.avatar_color:'#3157d5';return `<span class="avatar ${large?'large':''}" style="color:${color};background:${color}15">${e(initials(c.name))}</span>`;}
function toast(message){$('#toast').textContent=message;$('#toast').hidden=false;clearTimeout(toast.timer);toast.timer=setTimeout(()=>$('#toast').hidden=true,5500);}
async function api(path,method='GET',body){const response=await fetch(API+path,{method,credentials:'same-origin',headers:body?{'Content-Type':'application/json'}:{},body:body?JSON.stringify(body):undefined});let data=null;try{data=await response.json();}catch{}if(!response.ok){let detail=data?.detail;const message=Array.isArray(detail)?detail.map(x=>x.msg).join('. '):typeof detail==='string'?detail:response.status===401?'Tu sesión terminó. Vuelve a ingresar.':'No se pudo completar la solicitud.';const err=new Error(message);err.status=response.status;throw err;}return data;}
function empty(title,text,action=''){return `<div class="empty">${icon('leaf')}<h3>${e(title)}</h3><p>${e(text)}</p>${action}</div>`;}
function button(label,action,kind='',ico=''){return `<button class="button ${kind}" data-action="${e(action)}">${ico?icon(ico):''}${e(label)}</button>`;}
function heading(title,description,action=''){return `<div class="page-heading"><div><p class="eyebrow">NIDUVIA · TU FAMILIA, EN EQUILIBRIO</p><h1>${e(title)}</h1><p>${e(description)}</p></div>${action}</div>`;}
function note(text,type=''){return `<div class="note ${type}">${icon('info')}<p>${text}</p></div>`;}
function openModal(title,content){$('#modal').innerHTML=`<div class="modal-head"><h2 id="modal-title">${e(title)}</h2><button class="icon-button" data-action="close-modal" aria-label="Cerrar">×</button></div>${content}`;if(!$('#modal').open)$('#modal').showModal();}
function closeModal(){if($('#modal').open)$('#modal').close();$('#modal').replaceChildren();}
function errBox(){return '<div class="form-error" role="alert"></div>';}
function field(label,name,value='',type='text',extra=''){return `<label class="field"><span>${e(label)}</span><input name="${e(name)}" type="${type}" value="${e(value)}" ${extra}></label>`;}
function formData(form){return Object.fromEntries(new FormData(form));}
function auth(mode='login'){
  sessionEpoch++;routeGeneration++;refreshGeneration++;closeModal();$('#main').replaceChildren();Object.assign(S,{user:null,family:null,children:[],devices:[],alerts:[],requests:[],geofences:[],reports:null,downloads:null,selected:null,policy:null});
  $('#boot').hidden=true;$('#shell').hidden=true;$('#auth').hidden=false;
  const isSetup=mode==='setup',register=mode==='register',isNew=isSetup||register;
  $('#auth').innerHTML=`<div class="auth-story"><div class="auth-brand"><img src="assets/logo.svg" width="44" height="44" alt="">NIDUVIA</div><div><p class="eyebrow">CRECER TAMBIÉN ES ENCONTRAR EL EQUILIBRIO</p><h1>Su mundo digital.<br>Tu compañía.</h1><p>Acuerdos claros, tiempo para lo importante y la tranquilidad de estar presente.</p><div class="auth-points"><span>${icon('clock')} Hábitos saludables</span><span>${icon('shield')} Cuidado familiar</span></div></div><small>Un producto de Cloudata · Versión ${e(S.config.version||'1.0.0')}</small></div><div class="auth-form-side"><div class="auth-form-wrap"><p class="eyebrow">BIENVENIDO A TU ESPACIO</p><h2>${isSetup?'Empecemos por tu familia':register?'Crea tu espacio familiar':'Qué bueno tenerte aquí'}</h2><p>${isSetup?'Configura tu cuenta de administrador con el enlace de activación.':register?'Organiza el cuidado digital de todos desde un solo lugar.':'Ingresa para acompañar el día digital de tu familia.'}</p><form data-form="auth" data-mode="${mode}">${errBox()}${isNew?field('Tu nombre','name','','text','required maxlength="100" autocomplete="name"')+field('Nombre de tu familia','family_name','','text','required maxlength="100" placeholder="Familia Flores"'):''}${isSetup?field('Código de activación','token',setupToken,'password','required autocomplete="off"'):''}${field('Correo electrónico','email','','email','required autocomplete="username" maxlength="254"')}${field('Contraseña','password','','password',`required ${isNew?'minlength="12"':'minlength="1"'} maxlength="256" autocomplete="${isNew?'new-password':'current-password'}"`)}${isNew?'<p class="help">Usa al menos 12 caracteres. Esta cuenta es solo para adultos responsables.</p>':''}<button class="button" type="submit">${isNew?'Crear mi espacio familiar':'Ingresar a mi familia'}</button></form><div class="auth-divider">${mode!=='login'?'<button class="text-button" data-action="auth-login">Ya tengo cuenta</button>':S.config.setup_required?'<button class="text-button" data-action="auth-setup">Activar primera cuenta</button>':S.config.signup_enabled?'<span>¿Primera vez aquí? </span><button class="text-button" data-action="auth-register">Crear cuenta</button>':'El acceso lo administra tu familia.'}</div><p class="help" style="margin-top:24px">Niduvia muestra el estado real de cada equipo. Necesitarás instalar el aplicativo y conceder sus permisos para activar la protección.</p></div></div>`;
}
async function refresh(){const epoch=sessionEpoch,ticket=++refreshGeneration;const d=await api('/dashboard');if(epoch!==sessionEpoch||ticket!==refreshGeneration||!S.user)return;Object.assign(S,{family:d.family||S.family,children:d.children||[],devices:d.devices||[],alerts:d.alerts||[],requests:d.requests||[]});if(!S.selected||!child(S.selected))S.selected=S.children[0]?.id||null;}
function renderShell(){$('#build-version').textContent='VERSIÓN '+(S.config.version||'1.0.0');$('#auth').hidden=true;$('#boot').hidden=true;$('#shell').hidden=false;$('#family-name').textContent=S.family?.name||'Mi familia';$('#user-avatar').textContent=initials(S.user?.name);$('#request-bell').innerHTML=icon('bell')+(S.requests.some(x=>x.status==='pending')?'<i class="badge-dot"></i>':'');$('#navigation').innerHTML=navigation.map(([id,name,ico])=>`<a href="#/${id}" class="nav-link ${S.route===id?'active':''}">${icon(ico)}${name}${id==='requests'&&S.requests.filter(x=>x.status==='pending').length?`<span class="pill-count">${S.requests.filter(x=>x.status==='pending').length}</span>`:''}</a>`).join('');$('#crumb').textContent=navigation.find(x=>x[0]===S.route)?.[1]||'Mi cuenta';}
function illustration(){return '<svg viewBox="0 0 240 160" fill="none" aria-hidden="true"><circle cx="134" cy="83" r="67" fill="#dce6ff"/><circle cx="195" cy="38" r="10" fill="#c4d3ff"/><path d="M35 139h187" stroke="#adc0ee" stroke-width="2"/><rect x="93" y="45" width="69" height="94" rx="12" fill="white" stroke="#7a96e6" stroke-width="2"/><rect x="100" y="53" width="55" height="73" rx="6" fill="#edf2ff"/><circle cx="127" cy="80" r="13" fill="#3157d5"/><path d="M122 80l4 4 7-8" stroke="white" stroke-width="2.5"/><path d="M111 105h32M117 113h20" stroke="#b1c3ed" stroke-width="4" stroke-linecap="round"/><path d="M60 139v-30c0-10 12-10 12 0v30M184 139V99c0-9 11-9 11 0v40" stroke="#8fa8e7" stroke-width="8"/><path d="M61 119c-17-5-20-17-14-24 11 1 15 11 14 24M194 114c18-5 23-18 17-25-11 1-17 11-17 25" fill="#a8bde9"/></svg>';}
function profileCard(c){const devices=S.devices.filter(d=>d.child_id===c.id&&!d.revoked),online=devices.filter(d=>d.online),total=c.usage_today_seconds||0,limit=(c.policy?.daily_limit_minutes??120)*60+(c.bonus_minutes||0)*60;return `<article class="profile-card"><div class="profile-header">${avatar(c)}<div><h3>${e(c.name)}</h3><p>${e(c.age)} años · ${devices.length} ${devices.length===1?'equipo':'equipos'}</p></div><span class="pill profile-status ${online.length?'green':''}">${online.length?'En línea':devices.length?'Sin conexión':'Sin vincular'}</span></div><div class="usage-row"><strong class="usage-number">${minutes(total)}</strong><span class="usage-label">de ${minutes(limit)}</span></div><div class="progress"><span style="width:${Math.min(100,total/Math.max(limit,1)*100)}%"></span></div><div class="profile-meta"><span>Tiempo de hoy</span><span>${minutes(c.remaining_seconds??Math.max(0,limit-total))} disponibles</span></div><div class="profile-actions"><button class="button secondary small" data-action="edit-rules" data-id="${e(c.id)}">${icon('shield')}Configurar reglas</button><button class="button ghost small" data-action="pair" data-id="${e(c.id)}">${icon('plus')}Vincular</button></div></article>`;}
function chart(reports){const totals=new Map();for(const d of reports?.daily_usage||[])totals.set(d.date,(totals.get(d.date)||0)+Number(d.duration_seconds??d.total_seconds??d.seconds??0));const days=[...totals].sort(([a],[b])=>a.localeCompare(b)).map(([date,duration_seconds])=>({date,duration_seconds}));if(!days.length)return empty('La actividad aparecerá aquí','Cuando se conecte un equipo, podrás ver cómo se distribuye el tiempo de uso.');const max=Math.max(3600,...days.map(x=>x.duration_seconds));return `<div class="chart">${days.map(d=>{const sec=d.duration_seconds;return `<div class="chart-col"><span class="chart-value">${minutes(sec)}</span><div class="chart-bar" style="height:${Math.max(2,sec/max*130)}px" title="${e(d.date)}: ${minutes(sec)}"></div><span class="chart-label">${e(new Date(d.date+'T12:00:00').toLocaleDateString('es-PE',{weekday:'short'}))}</span></div>`;}).join('')}</div><div class="chart-key">Uso activo reportado por los dispositivos</div>`;}
function overview(){const usage=S.children.reduce((sum,c)=>sum+(c.usage_today_seconds||0),0),online=S.devices.filter(x=>x.online&&!x.revoked).length,pending=S.requests.filter(x=>x.status==='pending').length,unread=S.alerts.filter(x=>!x.read&&!x.read_at).length;return heading(`Hola, ${S.user.name.split(' ')[0]}`,new Date().toLocaleDateString('es-PE',{weekday:'long',day:'numeric',month:'long'})+' · Así va el día de tu familia.',button('Añadir perfil','add-child','','plus'))+`<section class="hero-band"><div><p class="eyebrow">MÁS TIEMPO PARA LO IMPORTANTE</p><h2>${S.children.length?'Cada buen hábito comienza con un pequeño acuerdo.':'Todo empieza con conocer a tu familia.'}</h2><p>${S.children.length?'Ajusta los límites a cada etapa y acompaña sus descubrimientos. Tú decides; Niduvia te ayuda a ponerlo en práctica.':'Crea un perfil, instala Niduvia en su equipo y elige juntos las reglas del día.'}</p></div><div class="hero-art">${illustration()}</div></section><section class="grid stats">${[[minutes(usage),'Tiempo digital hoy','clock','Uso activo, no tiempo encendido'],[online,'Equipos en línea','device',`${S.devices.filter(x=>!x.revoked).length} vinculados en total`],[pending,'Solicitudes pendientes','message','Un momento para conversar'],[unread,'Novedades por revisar','bell','Estado y eventos de tus equipos']].map(([v,label,ico,sub])=>`<article class="stat"><div class="stat-top"><span>${label}</span><span class="stat-icon">${icon(ico)}</span></div><strong class="stat-value">${v}</strong><small>${e(sub)}</small></article>`).join('')}</section><section><div class="panel-head"><div><h2>Los protagonistas</h2><p>Un cuidado distinto para cada etapa.</p></div></div>${S.children.length?`<div class="grid profile-grid">${S.children.map(profileCard).join('')}</div>`:`<div class="panel">${empty('Dale su propio espacio','Cada perfil tiene horarios, aplicaciones y reglas independientes.',button('Crear primer perfil','add-child','','plus'))}</div>`}</section><section class="grid two-cols section-gap"><div class="panel"><div class="panel-head"><div><h2>Su semana digital</h2><p>Pequeñas tendencias para mejores conversaciones.</p></div><a href="#/activity" class="small">Ver actividad</a></div>${chart(S.reports)}</div><div class="panel"><div class="panel-head"><div><h2>Lo más reciente</h2><p>Solo información que te ayuda a acompañar.</p></div></div>${alertsList(S.alerts.slice(0,4))}</div></section>`;}
function alertsList(items){return items.length?`<div class="list">${items.map(a=>`<div class="list-row"><span class="list-icon">${icon(a.type==='geofence_exit'?'pin':a.type==='sos'?'bell':'shield')}</span><div class="list-content"><strong>${e(a.title||a.type||'Novedad')}</strong><p>${e(a.message||a.description||'Revisa el estado del dispositivo.')}</p><p>${elapsed(a.created_at)}</p></div>${!a.read&&!a.read_at?`<button class="icon-button" data-action="read-alert" data-id="${e(a.id)}" aria-label="Marcar como leída">${icon('check')}</button>`:''}</div>`).join('')}</div>`:empty('Todo tranquilo por aquí','Las alertas de permisos, límites y ubicación aparecerán en este espacio.');}
function profiles(){return heading('Cada etapa, su propio espacio','Crea perfiles individuales y ajusta los acuerdos a su edad.',button('Añadir perfil','add-child','','plus'))+(S.children.length?`<div class="grid profile-grid">${S.children.map(profileCard).join('')}</div>`:`<div class="panel">${empty('Todavía no hay perfiles','Empieza con el nombre y la edad de tu hijo o hija.',button('Crear perfil','add-child'))}</div>`)+`<div class="section-gap">${note('Un perfil representa a una persona. Si usa varios dispositivos, vincúlalos al mismo perfil para administrar sus reglas desde aquí. El tiempo se comparte al sincronizar. Sin conexión, cada equipo aplica el último presupuesto conocido.','blue')}</div>`;}
function childTabs(){return `<div class="tabs" aria-label="Elegir perfil">${S.children.map(c=>`<button class="tab ${S.selected===c.id?'active':''}" data-action="select-child" data-id="${e(c.id)}">${e(c.name)}</button>`).join('')}</div>`;}
function toggle(label,name,checked,desc){return `<div class="switch-row"><div><h3>${label}</h3><p>${desc}</p></div><label class="toggle"><input type="checkbox" name="${e(name)}" ${checked?'checked':''} aria-label="${e(label)}"><span></span></label></div>`;}
function rules(){const c=child(S.selected),p=S.policy?.child_id===c?.id?S.policy:c?.policy;if(!c)return heading('Acuerdos que se adaptan a su día','Un punto de partida claro, que puedes ajustar en cualquier momento.')+`<div class="panel">${empty('Primero, crea un perfil','Las reglas se configuran por persona.',button('Añadir perfil','add-child'))}</div>`;if(!p)return heading('Reglas y límites','Cargando las reglas del perfil…');const categories=S.config.categories||[],apps=[...new Map(S.devices.filter(d=>d.child_id===c.id).flatMap(d=>d.applications||[]).map(x=>[x.id,x])).values()];return heading('Acuerdos que se adaptan a su día','Configura una vez. Ajusta cuando haga falta.')+childTabs()+`<form data-form="policy" data-id="${e(c.id)}" data-version="${e(p.version)}">${errBox()}<div class="grid policy-layout"><div class="stack"><section class="panel"><div class="panel-head"><div><h2>${icon('clock')} Tiempo y descanso</h2><p>Deja espacio para estudiar, jugar y desconectarse.</p></div></div><label class="field"><span>Tiempo máximo al día del perfil</span><output class="range-value" id="range-output">${minutes(p.daily_limit_minutes*60)}</output><input name="daily_limit_minutes" type="range" min="0" max="1440" step="1" value="${e(p.daily_limit_minutes)}"><span class="range-labels"><span>0 minutos</span><span>24 horas</span></span></label><div class="form-grid section-gap">${field('Empieza el descanso','bedtime_start',p.bedtime_start,'time','required')}${field('Termina el descanso','bedtime_end',p.bedtime_end,'time','required')}</div><label class="field section-gap"><span>Zona horaria</span><select name="timezone">${[...new Set(['America/Lima','America/Bogota','America/Mexico_City','America/Santiago','America/Argentina/Buenos_Aires','Europe/Madrid','UTC',p.timezone].filter(Boolean))].map(t=>`<option ${p.timezone===t?'selected':''}>${e(t)}</option>`).join('')}</select></label>${toggle('Pausa de actividad','paused',p.paused,'Bloquea el uso del perfil en los equipos con permisos activos.')}</section><section class="panel"><h2>Navegación con más cuidado</h2><p class="help">Las categorías usan listas de dominios. Los sitios permitidos tienen prioridad sobre los bloqueados.</p>${toggle('Búsqueda segura','safe_search',p.safe_search,'Aplica búsqueda segura en los motores compatibles con el filtro del equipo.')}<div class="category-grid">${categories.map(x=>`<label class="category-check"><input type="checkbox" name="category" value="${e(x.id)}" ${(p.blocked_categories||[]).includes(x.id)?'checked':''}><span>${e(x.name)}<small>${e(x.description||'Lista de dominios mantenida por Niduvia')}</small></span></label>`).join('')}</div><div class="form-grid section-gap"><label class="field"><span>Sitios bloqueados</span><textarea name="blocked_domains" placeholder="ejemplo.com&#10;otro-sitio.com">${e((p.blocked_domains||[]).join('\n'))}</textarea><span class="help">Un dominio por línea. Android incluye subdominios; Windows aplica hosts exactos.</span></label><label class="field"><span>Sitios permitidos</span><textarea name="allowed_domains" placeholder="colegio.edu">${e((p.allowed_domains||[]).join('\n'))}</textarea><span class="help">Excepciones a tus bloqueos.</span></label></div><div class="section-gap">${note('El filtro requiere el permiso correspondiente en cada equipo. DNS seguro de otras aplicaciones, VPN y servicios cifrados pueden limitarlo. Consulta el estado de protección en Dispositivos.')}</div></section><section class="panel"><h2>Aplicaciones y juegos</h2><p class="help">Elige una app detectada o indica su ejecutable de Windows o paquete Android.</p>${apps.length?`<div class="application-suggestions">${apps.map(a=>`<button type="button" class="chip" data-action="suggest-app" data-app="${e(a.id)}">${e(a.name||a.id)}</button>`).join('')}</div>`:''}<label class="field"><span>Aplicaciones bloqueadas</span><textarea name="blocked_apps" placeholder="RobloxPlayerBeta.exe&#10;com.roblox.client">${e((p.blocked_apps||[]).join('\n'))}</textarea></label><p class="help section-gap">Límites por aplicación (minutos diarios)</p><div id="app-limits">${Object.entries(p.app_limits||{}).map(([app,limit])=>appLimitRow(app,limit)).join('')}</div><button type="button" class="button secondary small" data-action="add-app-limit">${icon('plus')}Añadir límite</button></section><section class="panel"><h2>Ubicación y acompañamiento</h2>${toggle('Compartir ubicación del Android','location_enabled',p.location_enabled,'Solo se reporta si el teléfono tiene los permisos de ubicación concedidos. Puedes desactivarlo aquí.')}<p class="help section-gap">Las zonas seguras y las alertas de salida se configuran en Ubicación.</p></section></div><aside class="panel policy-summary">${avatar(c,true)}<h2 class="section-gap">Los acuerdos de ${e(c.name)}</h2><p class="help">${e(c.age)} años · versión ${e(p.version)}</p><div class="summary-item"><span>Tiempo diario</span><strong>${minutes(p.daily_limit_minutes*60)}</strong></div><div class="summary-item"><span>Descanso</span><strong>${e(p.bedtime_start)} – ${e(p.bedtime_end)}</strong></div><div class="summary-item"><span>Equipos vinculados</span><strong>${S.devices.filter(d=>d.child_id===c.id&&!d.revoked).length}</strong></div><div class="section-gap">${note('Un cambio se confirma en el dispositivo cuando vuelve a conectarse. Revisa la versión aplicada en Dispositivos.','blue')}</div><button type="button" class="button secondary section-gap" data-action="pair" data-id="${e(c.id)}">${icon('plus')}Vincular otro equipo</button></aside></div><div class="sticky-save"><p>Los cambios se aplicarán al sincronizar cada equipo.</p><button type="submit" class="button">Guardar acuerdos</button></div></form>`;}
function appLimitRow(app='',limit=30){return `<div class="application-rule"><input class="app-limit-name" value="${e(app)}" placeholder="Aplicación o paquete" aria-label="Identificador de aplicación" maxlength="200" required><input class="app-limit-value" type="number" min="0" max="1440" value="${e(limit)}" aria-label="Minutos diarios" required><button type="button" class="icon-button" data-action="remove-app-limit" aria-label="Quitar límite">×</button></div>`;}
function activity(){const r=S.reports||{},top=r.top_apps||[],blocked=r.blocked_events||[];return heading('Entender antes de ajustar','Actividad reportada en los últimos siete días.')+`<div class="grid two-cols"><section class="panel"><div class="panel-head"><div><h2>Tiempo a lo largo de la semana</h2><p>Se cuenta el uso activo de las aplicaciones.</p></div></div>${chart(r)}</section><section class="panel"><h2>Aplicaciones más utilizadas</h2>${top.length?`<div class="list">${top.slice(0,8).map(a=>`<div class="list-row"><span class="list-icon">${icon('device')}</span><div class="list-content"><strong>${e(a.app_name||a.name)}</strong><p>${e(a.child_name||child(a.child_id)?.name||'Actividad familiar')}</p></div><span class="list-trailing">${minutes(a.duration_seconds??a.total_seconds??a.seconds)}</span></div>`).join('')}</div>`:empty('Aún no hay actividad','Instala Niduvia y concede los permisos para ver las apps utilizadas.')}</section></div><section class="panel section-gap"><div class="panel-head"><div><h2>Bloqueos y novedades</h2><p>Una oportunidad para revisar juntos sus acuerdos.</p></div></div>${blocked.length?`<div class="table-wrap"><table><thead><tr><th>Perfil</th><th>Actividad</th><th>Fecha</th></tr></thead><tbody>${blocked.slice(0,60).map(b=>`<tr><td>${e(b.child_name||child(b.child_id)?.name||'Perfil')}</td><td>${e(b.app_name||b.domain||b.type)}</td><td>${e(dateLabel(b.occurred_at||b.created_at))}</td></tr>`).join('')}</tbody></table></div>`:empty('No hay bloqueos reportados','Los registros aparecerán cuando un equipo envíe este tipo de evento.')}</section>`;}
function devices(){const list=S.devices.filter(d=>!d.revoked);return heading('La protección empieza en cada equipo','Comprueba permisos, conexión y reglas aplicadas.',button('Vincular equipo','pair','','plus'))+`<section class="panel">${list.length?`<div class="table-wrap"><table><thead><tr><th>Dispositivo</th><th>Perfil</th><th>Conexión</th><th>Protección reportada</th><th>Reglas</th><th></th></tr></thead><tbody>${list.map(d=>`<tr><td><strong>${e(d.name)}</strong><small>${e(d.platform)} · v${e(d.agent_version||'—')}${d.battery_level!=null?' · '+e(d.battery_level)+'% batería':''}</small></td><td>${e(child(d.child_id)?.name||'—')}</td><td><span class="pill ${d.online?'green':''}">${d.online?'En línea':'Sin conexión'}</span><small>${elapsed(d.last_seen)}</small></td><td>${permissionTags(d)}</td><td><span class="pill ${d.online&&d.applied_policy_version===d.policy_version?'green':d.online?'amber':''}">${!d.online?'Último reporte':d.applied_policy_version===d.policy_version?'Al día':'Pendiente'}</span><small>Aplicada ${e(d.applied_policy_version??'—')} / ${e(d.policy_version??'—')}</small></td><td><button class="button secondary small" data-action="revoke" data-id="${e(d.id)}">Desvincular</button></td></tr>`).join('')}</tbody></table></div>`:empty('Conecta su primer equipo','Un código vincula la instalación al perfil que elijas.',button('Vincular dispositivo','pair','','plus'))}</section><div class="section-gap">${note('Desvincular revoca la comunicación con el servidor. Para retirar la protección local, utiliza la desinstalación autorizada en el equipo. Un usuario con permisos de administrador puede modificar o quitar los controles.','blue')}</div>`;}
function permissionTags(device) {
  const names = {
    usage_access:'Uso', accessibility:'Control de apps', notifications:'Avisos',
    location:'Ubicación', vpn:'Filtro DNS', service:'Servicio',
    foreground_monitor:'Uso activo', session_lock:'Límite de sesión', hosts_filter:'Filtro web',
    battery_optimization_exempt:'Actividad en segundo plano',
  };
  const locationEnabled = device.platform === 'android' && child(device.child_id)?.policy?.location_enabled;
  const entries = Object.entries(device.permissions || {}).filter(([key]) =>
    Object.hasOwn(names, key) && (key !== 'location' || locationEnabled)
  );
  if (!entries.length) return '<span class="help">Sin reporte de permisos</span>';
  const tags = entries.map(([key, enabled]) => {
    const tone = device.online ? (enabled ? 'green' : 'amber') : '';
    const status = device.online ? (enabled ? 'activo' : 'revisar') : (enabled ? 'estaba activo' : 'inactivo');
    return `<span class="pill ${tone}">${names[key]}: ${status}</span>`;
  });
  return `<div class="permission-tags">${tags.join('')}</div>`;
}
function androidLocationDevice(childId) {
  const devices = S.devices.filter(device => device.child_id === childId && device.platform === 'android' && !device.revoked);
  let latest = null;
  let latestTime = -Infinity;
  for (const device of devices) {
    const reported = Date.parse(device.last_location?.occurred_at);
    if (reported > latestTime) {
      latest = device;
      latestTime = reported;
    }
  }
  return latest || devices[0];
}
function requests(){const all=[...S.requests].sort((a,b)=>(a.status==='pending'?-1:1)-(b.status==='pending'?-1:1));return heading('Un poco más de tiempo, una conversación','Revisa lo que necesitan y decide con contexto.')+`<section class="panel">${all.length?`<div class="list">${all.map(r=>`<article class="list-row">${avatar(child(r.child_id)||{name:'N'})}<div class="list-content"><strong>${e(child(r.child_id)?.name||r.child_name||'Perfil')} pide ${e(r.minutes)} minutos más</strong><p>${e(r.reason||'Sin comentario adicional')}</p><p>${elapsed(r.created_at)}</p></div>${r.status==='pending'?`<div class="actions-inline"><button class="button small" data-action="approve" data-id="${e(r.id)}" data-minutes="${e(r.minutes)}">Aprobar</button><button class="button secondary small" data-action="deny" data-id="${e(r.id)}">Ahora no</button></div>`:`<span class="pill ${r.status==='approved'?'green':''}">${r.status==='approved'?'Aprobada':'No aprobada'}</span>`}</article>`).join('')}</div>`:empty('No hay solicitudes pendientes','Desde el aplicativo pueden pedirte tiempo extra y explicarte para qué lo necesitan.')}</section><section class="panel section-gap"><h2>Alertas de la familia</h2>${alertsList(S.alerts)}</section>`;}
function places(){return heading('Cerca, incluso a la distancia','Ubicación compartida y zonas seguras en Android.',button('Añadir zona','add-zone','','plus'))+`${note('La ubicación es voluntaria y requiere permisos en Android, además de estar activada en las reglas del perfil. Siempre mostramos la fecha del último reporte.','blue')}<div class="grid profile-grid section-gap">${S.children.map(c=>{const d=androidLocationDevice(c.id),l=c.policy?.location_enabled?d?.last_location:null;return `<section class="panel"><div class="profile-header">${avatar(c)}<div><h3>${e(c.name)}</h3><p>${d?e(d.name):'Sin Android vinculado'}</p></div></div>${l?`<p class="loc-coords">${e(l.latitude)}, ${e(l.longitude)}</p><p class="help">${e(dateLabel(l.occurred_at||l.timestamp||l.created_at))}</p><a class="button secondary small" target="_blank" rel="noopener noreferrer" href="https://www.openstreetmap.org/?mlat=${encodeURIComponent(l.latitude)}&mlon=${encodeURIComponent(l.longitude)}#map=16/${encodeURIComponent(l.latitude)}/${encodeURIComponent(l.longitude)}">Abrir en OpenStreetMap</a>`:empty('Sin ubicación reportada',d?'Comprueba los permisos de ubicación y la conexión del teléfono.':'Vincula un teléfono Android para habilitar esta función.')}</section>`;}).join('')||`<div class="panel">${empty('Crea primero un perfil','Después podrás asociar su teléfono y configurar zonas seguras.')}</div>`}</div><section class="panel section-gap"><h2>Zonas seguras</h2><p class="help">Niduvia puede avisarte cuando un reporte de ubicación cruza el límite de una zona.</p>${S.geofences.length?`<div class="list">${S.geofences.map(g=>`<div class="list-row"><span class="list-icon">${icon('pin')}</span><div class="list-content"><strong>${e(g.name)}</strong><p>${e(child(g.child_id)?.name||'Perfil')} · radio ${e(g.radius_meters)} m</p><p class="loc-coords">${e(g.latitude)}, ${e(g.longitude)}</p></div><button class="icon-button" data-action="delete-zone" data-id="${e(g.id)}" aria-label="Eliminar ${e(g.name)}">${icon('trash')}</button></div>`).join('')}</div>`:empty('Sus lugares importantes','Añade el hogar, el colegio u otra zona acordada en familia.')}</section>`;}
function downloads(){const artifacts=S.downloads?.artifacts||[];return heading('Tres pasos para empezar','Instala Niduvia en el equipo que quieres acompañar.')+`<div class="grid download-grid">${['windows','android'].map(platform=>{const a=artifacts.find(x=>x.platform===platform);return `<section class="panel download-card"><div class="platform">${icon(platform)}</div><h2>${platform==='windows'?'Para Windows 11':'Para Android'}</h2><p>${platform==='windows'?'Un instalador para vincular la cuenta del menor y aplicar sus acuerdos.':'El aplicativo que acompaña su tiempo digital, con permisos visibles y guiados.'}</p><ul>${(platform==='windows'?['Horarios y límites de sesión','Reglas de apps y dominios','Políticas guardadas sin conexión']:['Control de apps con accesibilidad','Ubicación opcional y botón de ayuda','Filtro DNS mediante VPN local']).map(x=>`<li>${x}</li>`).join('')}</ul>${a&&a.url?`<a class="button" href="${e(safeDownloadUrl(a.url))}">${icon('download')}Descargar ${platform==='windows'?'instalador':'APK'} ${e(a.version||S.downloads?.version||'')}</a><p class="help section-gap">${e(a.label||a.filename||'')} ${a.signed===false?'· Sin firma comercial':''}</p>${a.sha256?`<details class="checksum"><summary>Ver SHA-256</summary>${e(a.sha256)}</details>`:''}`:`<span class="pill amber">Instalador todavía no publicado</span><p class="help section-gap">Aparecerá aquí cuando exista un archivo verificado para esta versión.</p>`}</section>`;}).join('')}</div><div class="steps"><div class="step"><span>1</span><strong>Elige su perfil</strong>Usa un perfil por persona y prepara las reglas básicas.</div><div class="step"><span>2</span><strong>Genera un código</strong>El código es de un solo uso y caduca a los diez minutos.</div><div class="step"><span>3</span><strong>Vincula y comprueba</strong>Concede los permisos en el equipo y revisa que figure en línea.</div></div><div class="section-gap actions-inline">${button('Generar código de vinculación','pair','','plus')}</div>`;}
function safeDownloadUrl(url){try{const u=new URL(url,location.origin);return u.origin===location.origin&&u.pathname.startsWith('/niduvia/downloads/')?u.href:'#';}catch{return '#';}}
function account(){return heading('Tu espacio familiar','Información de la cuenta que administra Niduvia.')+`<section class="panel" style="max-width:650px"><div class="profile-header">${avatar({name:S.user.name},true)}<div><h2>${e(S.user.name)}</h2><p class="help">Adulto responsable</p></div></div><div class="summary-item"><span>Correo</span><strong>${e(S.user.email)}</strong></div><div class="summary-item"><span>Familia</span><strong>${e(S.family.name)}</strong></div><div class="summary-item"><span>Versión</span><strong>${e(S.config.version||'1.0.0')}</strong></div><div class="section-gap">${note('Guarda tu contraseña de forma segura. El aplicativo del menor se vincula con un código temporal, sin compartir esta contraseña.','blue')}</div><div class="section-gap">${button('Cerrar sesión','logout','secondary','logout')}</div></section>`;}
async function render(){if(!S.user)return;renderShell();const renderers={overview,profiles,activity,rules,places,requests,devices,downloads,account};$('#main').innerHTML=(renderers[S.route]||overview)();}
function expireSession(error, epoch) {
  if (error.status !== 401 || epoch !== sessionEpoch || !S.user) return false;
  auth();
  toast('Tu sesión terminó. Vuelve a ingresar.');
  return true;
}

async function route() {
  if (!S.user) return;
  const ticket = ++routeGeneration;
  const epoch = sessionEpoch;
  const page = location.hash.replace('#/', '') || 'overview';
  const routeName = navigation.some(([id]) => id === page) || page === 'account' ? page : 'overview';
  const selected = S.selected;
  S.route = routeName;
  $('#sidebar').classList.remove('open');
  try {
    const result = {};
    if (['devices', 'places', 'requests'].includes(routeName)) await refresh();
    if (routeName === 'rules' && selected) result.policy = await api(`/children/${selected}/policy`);
    if (['activity', 'overview'].includes(routeName)) result.reports = await api('/reports?days=7');
    if (routeName === 'places') result.geofences = await api('/geofences');
    if (routeName === 'downloads') result.downloads = await api('/downloads');
    if (!S.user || epoch !== sessionEpoch || ticket !== routeGeneration) return;
    if (routeName === 'rules' && selected !== S.selected) return;
    Object.assign(S, result);
    await render();
  } catch (error) {
    if (expireSession(error, epoch) || epoch !== sessionEpoch || ticket !== routeGeneration) return;
    renderShell();
    $('#main').innerHTML = heading('No se pudo cargar esta sección', error.message, button('Volver a intentar', 'retry-route'));
  }
}
function addChildModal(){openModal('Un espacio para cada uno',`<p class="help">Puedes ajustar los acuerdos después de crear el perfil.</p><form data-form="child">${errBox()}<div class="form-grid">${field('Nombre','name','','text','required maxlength="60" autocomplete="off"')}${field('Edad','age','10','number','required min="1" max="17"')}</div><label class="field section-gap"><span>Color del perfil</span><select name="avatar_color"><option value="#3157d5">Azul Cloudata</option><option value="#287a4b">Verde</option><option value="#9b5ab8">Violeta</option><option value="#d97842">Naranja</option></select></label><div class="form-actions"><button type="button" class="button secondary" data-action="close-modal">Cancelar</button><button class="button" type="submit">Crear perfil</button></div></form>`);}
function pairModal(id=S.selected){if(!S.children.length){addChildModal();return;}openModal('Vincula su equipo',`<p class="help">Instala Niduvia y escribe el código que vamos a generar.</p><form data-form="pair">${errBox()}<div class="form-grid"><label class="field"><span>Perfil</span><select name="child_id">${S.children.map(c=>`<option value="${e(c.id)}" ${id===c.id?'selected':''}>${e(c.name)}</option>`).join('')}</select></label><label class="field"><span>Dispositivo</span><select name="platform"><option value="windows">Windows 11</option><option value="android">Android</option></select></label></div><div class="form-actions"><button class="button" type="submit">Generar código seguro</button></div></form>`);}
function zoneModal(){if(!S.children.length){addChildModal();return;}openModal('Un lugar importante',`<form data-form="zone">${errBox()}<div class="form-grid">${field('Nombre del lugar','name','','text','required maxlength="80" placeholder="Colegio"')}<label class="field"><span>Perfil</span><select name="child_id">${S.children.map(c=>`<option value="${e(c.id)}">${e(c.name)}</option>`).join('')}</select></label>${field('Latitud','latitude','','number','required min="-90" max="90" step="any" placeholder="-12.0464"')}${field('Longitud','longitude','','number','required min="-180" max="180" step="any" placeholder="-77.0428"')}${field('Radio de la zona (metros)','radius_meters','300','number','required min="100" max="50000"')}</div><p class="help section-gap">Puedes obtener las coordenadas desde un mapa. Se comparan con la ubicación que reporte el teléfono, no con seguimiento continuo en tiempo real.</p><div class="form-actions"><button type="button" class="button secondary" data-action="close-modal">Cancelar</button><button class="button" type="submit">Guardar zona</button></div></form>`);}
function confirmation(title,text,action,id){openModal(title,`<p class="help">${e(text)}</p><div class="form-actions"><button class="button secondary" data-action="close-modal">Cancelar</button><button class="button danger" data-action="${e(action)}" data-id="${e(id)}">Confirmar</button></div>`);}
document.addEventListener('click', async event => {
  const control = event.target.closest('[data-action],[data-route]');
  if (!control || control.disabled) return;
  const {action, route:target, id, minutes:requestedMinutes, app, code} = control.dataset;
  if (target) {
    location.hash = '/' + target;
    return;
  }
  const epoch = sessionEpoch;
  const view = routeGeneration;
  const sameSession = () => epoch === sessionEpoch && S.user;
  const sameView = () => sameSession() && view === routeGeneration;
  const reloadView = async (message='') => {
    if (!sameSession()) return;
    await refresh();
    if (!sameView()) return;
    await render();
    if (message) toast(message);
  };
  const changesData = ['confirm-delete-zone', 'confirm-revoke', 'approve', 'deny', 'read-alert', 'logout'].includes(action);
  if (changesData) control.disabled = true;
  try {
    switch (action) {
      case 'menu': $('#sidebar').classList.toggle('open'); break;
      case 'close-modal': closeModal(); break;
      case 'auth-login': if (!authPending) auth(); break;
      case 'auth-register': if (!authPending) auth('register'); break;
      case 'auth-setup': if (!authPending) auth('setup'); break;
      case 'retry-route': await route(); break;
      case 'add-child': addChildModal(); break;
      case 'pair': pairModal(id); break;
      case 'edit-rules':
        S.selected = id;
        S.policy = null;
        if (location.hash === '#/rules') await route();
        else location.hash = '/rules';
        break;
      case 'select-child':
        S.selected = id;
        S.policy = null;
        await route();
        break;
      case 'add-app-limit':
        $('#app-limits').insertAdjacentHTML('beforeend', appLimitRow());
        break;
      case 'remove-app-limit': control.closest('.application-rule').remove(); break;
      case 'suggest-app': {
        const area = $('[name=blocked_apps]');
        const values = area.value.split('\\n').filter(Boolean);
        if (!values.some(value=>value.trim().toLowerCase() === app.toLowerCase())) area.value = [...values, app].join('\\n');
        toast('Aplicación añadida al bloqueo. Guarda los acuerdos.');
        break;
      }
      case 'copy-code':
        if (!navigator.clipboard) toast('Selecciona y copia el código que aparece en pantalla.');
        else {
          await navigator.clipboard.writeText(code);
          toast('Código copiado');
        }
        break;
      case 'add-zone': zoneModal(); break;
      case 'delete-zone':
        confirmation('Eliminar zona', 'Dejarás de recibir alertas para esta zona.', 'confirm-delete-zone', id);
        break;
      case 'confirm-delete-zone':
        await api('/geofences/'+id, 'DELETE');
        if (sameSession() && control.isConnected) closeModal();
        if (sameView()) {
          await route();
          toast('Zona eliminada');
        }
        break;
      case 'revoke':
        confirmation('Desvincular dispositivo', 'El dispositivo dejará de recibir reglas cuando vuelva a conectarse.', 'confirm-revoke', id);
        break;
      case 'confirm-revoke':
        await api('/devices/'+id+'/revoke', 'POST');
        if (sameSession() && control.isConnected) closeModal();
        await reloadView('Dispositivo desvinculado');
        break;
      case 'approve':
        await api('/requests/'+id+'/approve', 'POST', {minutes:Number(requestedMinutes)});
        await reloadView('Tiempo aprobado. Se aplicará al sincronizar.');
        break;
      case 'deny':
        await api('/requests/'+id+'/deny', 'POST');
        await reloadView('Solicitud respondida');
        break;
      case 'read-alert':
        await api('/alerts/'+id+'/read', 'POST');
        await reloadView();
        break;
      case 'logout':
        await api('/auth/logout', 'POST');
        if (sameSession()) auth();
        break;
    }
  } catch (error) {
    if (!expireSession(error, epoch) && epoch === sessionEpoch) toast(error.message);
  } finally {
    if (changesData) control.disabled = false;
  }
});
document.addEventListener('input',event=>{if(event.target.name==='daily_limit_minutes')$('#range-output').textContent=minutes(event.target.value*60);});
function domains(text){return [...new Set(String(text||'').split(/[\s,;]+/).filter(Boolean).map(x=>{try{return new URL(x.includes('://')?x:'https://'+x).hostname.toLowerCase();}catch{throw new Error('Revisa los dominios: '+x);}}))];}
function policyPayload(form, data) {
  const limits = Object.create(null);
  for (const row of $$('.application-rule', form)) {
    const name = $('.app-limit-name', row).value.trim().toLowerCase();
    if (!name) continue;
    if (Object.hasOwn(limits, name)) throw new Error('Usa un solo límite por aplicación.');
    limits[name] = Number($('.app-limit-value', row).value);
  }
  return {
    version:Number(form.dataset.version), daily_limit_minutes:Number(data.daily_limit_minutes),
    bedtime_start:data.bedtime_start, bedtime_end:data.bedtime_end, timezone:data.timezone,
    paused:form.elements.paused.checked, safe_search:form.elements.safe_search.checked,
    location_enabled:form.elements.location_enabled.checked,
    blocked_domains:domains(data.blocked_domains), allowed_domains:domains(data.allowed_domains),
    blocked_apps:[...new Set(data.blocked_apps.split(/[\n,;]+/).map(name=>name.trim()).filter(Boolean))],
    blocked_categories:new FormData(form).getAll('category'), app_limits:limits,
  };
}

function showPairingCode(result, data) {
  const platform = data.platform === 'windows' ? 'Windows 11' : 'Android';
  openModal('Código de vinculación', `
    <p class="help">Código para ${e(child(data.child_id)?.name)} · ${platform}</p>
    <div class="pair-code">${e(result.code)}</div>
    <p class="help">Caduca el ${e(dateLabel(result.expires_at))}. Solo puede usarse una vez.</p>
    <ol class="modal-steps">
      <li>Descarga e instala Niduvia en el equipo.</li>
      <li>Abre el asistente e introduce este código.</li>
      <li>Concede los permisos y comprueba la conexión en este panel.</li>
    </ol>
    <div class="form-actions">
      <button class="button secondary" data-action="copy-code" data-code="${e(result.code)}">Copiar código</button>
      <a class="button" href="#/downloads" data-action="close-modal">Ver instaladores</a>
    </div>`);
}

document.addEventListener('submit', async event => {
  const form = event.target.closest('form[data-form]');
  if (!form) return;
  event.preventDefault();
  const submit = $('[type=submit]', form);
  if (submit?.disabled) return;
  const errorBox = $('.form-error', form);
  const kind = form.dataset.form;
  const authForm = kind === 'auth';
  if (authForm && authPending) return;

  const epoch = sessionEpoch;
  const view = routeGeneration;
  const selected = S.selected;
  const sessionIsCurrent = () => epoch === sessionEpoch && S.user;
  const viewIsCurrent = () => sessionIsCurrent() && view === routeGeneration;
  const dialogIsCurrent = () => sessionIsCurrent() && form.isConnected && $('#modal').open;
  const data = formData(form);
  errorBox.textContent = '';
  if (submit) submit.disabled = true;
  if (authForm) authPending = true;

  try {
    switch (kind) {
      case 'auth': {
        const mode = form.dataset.mode;
        const body = mode === 'login' ? {email:data.email,password:data.password} : data;
        const identity = await api('/auth/' + mode, 'POST', body);
        if (epoch !== sessionEpoch) return;
        S.user = identity.user;
        S.family = identity.family;
        S.config.setup_required = false;
        setupToken = '';
        await refresh();
        await route();
        break;
      }
      case 'child': {
        const created = await api('/children', 'POST', {...data,age:Number(data.age)});
        if (!sessionIsCurrent()) return;
        if (dialogIsCurrent()) closeModal();
        await refresh();
        if (viewIsCurrent()) {
          S.selected = created.id;
          await route();
          toast('Perfil creado. Ya puedes vincular su equipo.');
        }
        break;
      }
      case 'pair': {
        const result = await api(`/children/${data.child_id}/pairing-code`, 'POST', {platform:data.platform});
        if (dialogIsCurrent()) showPairingCode(result, data);
        break;
      }
      case 'policy': {
        const childId = form.dataset.id;
        const updated = await api(`/children/${childId}/policy`, 'PUT', policyPayload(form, data));
        if (!sessionIsCurrent()) return;
        await refresh();
        if (viewIsCurrent() && selected === S.selected && childId === S.selected) {
          S.policy = updated;
          await render();
          toast('Acuerdos guardados. Revisa la versión aplicada en cada equipo.');
        }
        break;
      }
      case 'zone': {
        await api('/geofences', 'POST', {...data,latitude:Number(data.latitude),longitude:Number(data.longitude),radius_meters:Number(data.radius_meters)});
        if (!sessionIsCurrent()) return;
        if (dialogIsCurrent()) closeModal();
        if (viewIsCurrent()) {
          await route();
          toast('Zona guardada');
        }
        break;
      }
    }
  } catch (error) {
    if (epoch !== sessionEpoch) return;
    if (!authForm && expireSession(error, epoch)) return;
    errorBox.textContent = error.message;
    if (kind === 'policy' && error.status === 409) {
      errorBox.textContent += ' Recarga las reglas antes de volver a guardarlas.';
    }
  } finally {
    if (submit) submit.disabled = false;
    if (authForm) authPending = false;
  }
});
window.addEventListener('hashchange',route);
$('#modal').addEventListener('click',event=>{if(event.target===$('#modal')){const r=$('#modal').getBoundingClientRect();if(event.clientX<r.left||event.clientX>r.right||event.clientY<r.top||event.clientY>r.bottom)closeModal();}});
async function start(){try{S.config=await api('/config');try{const identity=await api('/auth/me');S.user=identity.user;S.family=identity.family;await refresh();await route();}catch(err){if(err.status===401)auth(setupToken?'setup':'login');else throw err;}}catch(err){$('#boot').hidden=true;$('#auth').hidden=false;$('#auth').className='auth-fail';$('#auth').innerHTML=`<img src="assets/logo.svg" width="50" height="50" alt=""><h1 class="section-gap">No pudimos conectar con Niduvia</h1><p class="help">${e(err.message)}</p><button class="button" data-action="retry">Volver a intentar</button>`;document.addEventListener('click',ev=>{if(ev.target.closest('[data-action=retry]'))location.reload();},{once:true});}}
setInterval(async () => {
  const livePages = ['overview', 'profiles', 'devices', 'requests', 'places'];
  if (!S.user || document.hidden || $('#modal').open || !livePages.includes(S.route)) return;
  const epoch = sessionEpoch;
  const view = routeGeneration;
  try {
    await refresh();
    const report = S.route === 'overview' ? await api('/reports?days=7') : null;
    if (epoch !== sessionEpoch || view !== routeGeneration || $('#modal').open) return;
    if (report) S.reports = report;
    await render();
  } catch (error) {
    if (!expireSession(error, epoch) && epoch === sessionEpoch)
      toast('No se pudo actualizar. Los datos mostrados pueden no ser recientes.');
  }
}, 30000);
start();
