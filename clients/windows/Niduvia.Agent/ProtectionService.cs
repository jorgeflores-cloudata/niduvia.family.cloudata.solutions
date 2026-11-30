using System.Diagnostics;
using System.IO.Pipes;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Security.AccessControl;
using System.Security.Principal;
using System.ServiceProcess;
using System.Text;
using System.Text.Json;
using Niduvia.Core;

namespace Niduvia.Agent;

internal sealed class ProtectionService:ServiceBase
{
    private readonly object gate=new();
    private readonly CancellationTokenSource stop=new();
    private readonly HttpClient http;
    private readonly Action<AgentState> persist;
    private Task[] workers=[];
    private readonly System.Collections.Concurrent.ConcurrentDictionary<int,Task> clients=new();
    private int clientSequence;
    private readonly Dictionary<string,DateTimeOffset> lastBlocked=[];
    private readonly Dictionary<int,DateTimeOffset> sessionLastSeen=[];
    private readonly Dictionary<int,DateTimeOffset> sessionLastLaunch=[];
    private AgentState state=new();
    private string hostsRevision="";
    private DateTimeOffset lastHostsAttempt=DateTimeOffset.MinValue;
    private DateTimeOffset lastSave=DateTimeOffset.MinValue;
    private DateTimeOffset accountCheckedAt=DateTimeOffset.MinValue;
    private string checkedAccountSid="";
    private string accountWarning="";
    private bool storageReady=true;
    public ProtectionService():this(new(),new HttpClient{Timeout=TimeSpan.FromSeconds(8)},ProtectedStore.Save){}
    internal ProtectionService(AgentState initial,HttpClient client,Action<AgentState> save)
    {state=initial;http=client;persist=save;ServiceName="Niduvia";CanStop=true;CanShutdown=true;AutoLog=true;}
    internal AgentState Snapshot { get {lock(gate)return state;} }
    internal void ReplaceConfiguration(AgentState next)
    {
        lock(gate){persist(next);state=next;storageReady=true;lastSave=DateTimeOffset.UtcNow;hostsRevision="";checkedAccountSid="";accountCheckedAt=DateTimeOffset.MinValue;accountWarning="";}
    }
    protected override void OnStart(string[] args)
    {
        try {state=ProtectedStore.Load();}catch(Exception e){storageReady=false;state.StorageError="No se pudo leer la configuración. No se sobrescribió el archivo: "+e.Message;}
        workers=[Task.Run(()=>Listen(stop.Token)),Task.Run(()=>ProtectLoop(stop.Token)),Task.Run(()=>SyncLoop(stop.Token))];
    }
    protected override void OnStop()
    {
        stop.Cancel();RequestAdditionalTime(15000);
        try{Task.WhenAll(workers.Concat(clients.Values)).Wait(TimeSpan.FromSeconds(12));}catch{}
        lock(gate){if(storageReady)try{Save();}catch{}try{HostsFilter.Clear();}catch{}}
    }
    protected override void OnShutdown()=>OnStop();
    private void Save()
    {
        if(!storageReady)throw new InvalidOperationException("La configuración dañada requiere volver a vincular o desvincular expresamente el equipo.");
        try{persist(state);state.StorageError="";lastSave=DateTimeOffset.UtcNow;}
        catch{state.StorageError="No se pudo guardar el estado local. Revisa el espacio y los permisos de NIDUVIA.";throw;}
    }
    private async Task Listen(CancellationToken token)
    {
        while(!token.IsCancellationRequested)
        {
            NamedPipeServerStream? pipe=null;
            try
            {
                var security=new PipeSecurity();
                security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.AuthenticatedUserSid,null),PipeAccessRights.ReadWrite,AccessControlType.Allow));
                security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid,null),PipeAccessRights.FullControl,AccessControlType.Allow));
                pipe=NamedPipeServerStreamAcl.Create(PipeClient.PipeName,PipeDirection.InOut,8,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,security);
                await pipe.WaitForConnectionAsync(token);
                var connected=pipe;pipe=null;var id=Interlocked.Increment(ref clientSequence);
                var task=HandlePipe(connected,token);clients[id]=task;
                _=task.ContinueWith(_=>{clients.TryRemove(id,out var ignored);},CancellationToken.None,TaskContinuationOptions.ExecuteSynchronously,TaskScheduler.Default);
            }
            catch(OperationCanceledException)when(token.IsCancellationRequested){pipe?.Dispose();return;}
            catch{pipe?.Dispose();try{await Task.Delay(500,token);}catch(OperationCanceledException){return;}}
        }
    }
    private async Task HandlePipe(NamedPipeServerStream pipe,CancellationToken serviceToken)
    {
        await using(pipe)
        using(var deadline=CancellationTokenSource.CreateLinkedTokenSource(serviceToken))
        {
            deadline.CancelAfter(TimeSpan.FromSeconds(12));
            using var reader=new StreamReader(pipe,Encoding.UTF8,false,4096,true);
            await using var writer=new StreamWriter(pipe,new UTF8Encoding(false),4096,true){AutoFlush=true};
            try
            {
                if(!Native.GetNamedPipeClientProcessId(pipe.SafePipeHandle.DangerousGetHandle(),out var clientPid))throw new UnauthorizedAccessException("No se pudo verificar el cliente.");
                using var client=Process.GetProcessById((int)clientPid);
                if(!string.Equals(client.MainModule?.FileName,Environment.ProcessPath,StringComparison.OrdinalIgnoreCase))throw new UnauthorizedAccessException("Cliente no autorizado.");
                string sid="";bool admin=false;
                pipe.RunAsClient(()=>{using var identity=WindowsIdentity.GetCurrent(true);sid=identity?.User?.Value??"";admin=identity!=null&&new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator);});
                var line=await reader.ReadLineAsync(deadline.Token)??throw new InvalidDataException("Solicitud vacía.");
                if(line.Length>32768)throw new InvalidDataException("Solicitud demasiado grande.");
                using var document=JsonDocument.Parse(line);var body=document.RootElement;
                var action=body.GetProperty("action").GetString();
                object response;
                if(action=="enroll")
                {
                    if(!admin)throw new UnauthorizedAccessException("La vinculación requiere una cuenta administradora.");
                    response=await Enroll(body,deadline.Token);
                }
                else if(action=="disconnect")
                {
                    if(!admin)throw new UnauthorizedAccessException("Solo un administrador puede desvincular este equipo.");
                    ReplaceConfiguration(new());HostsFilter.Clear();response=new{ok=true};
                }
                else
                {
                    lock(gate)if(!admin&&sid!=state.ChildSid)throw new UnauthorizedAccessException("La sesión no corresponde al perfil vinculado.");
                    if(action=="status") {lock(gate)response=Status();}
                    else if(action=="sample")
                    {
                        if(sid!=state.ChildSid)throw new UnauthorizedAccessException("Solo la sesión del menor informa actividad.");
                        var now=DateTimeOffset.UtcNow;
                        var app=body.GetProperty("app_name").GetString()??"";
                        var seconds=Math.Clamp(body.GetProperty("seconds").GetInt32(),0,10);
                        bool? lockSucceeded=body.TryGetProperty("lock_succeeded",out var lockResult)&&lockResult.ValueKind is JsonValueKind.True or JsonValueKind.False?lockResult.GetBoolean():null;
                        response=RecordSample(sid,app,seconds,client.SessionId,now,lockSucceeded);
                    }
                    else if(action=="request")
                    {
                        var minutes=Math.Clamp(body.GetProperty("minutes").GetInt32(),5,120);
                        var reason=body.TryGetProperty("reason",out var reasonValue)?reasonValue.GetString():"";
                        using var result=await Send(HttpMethod.Post,"agent/requests",new{type="extra_time",minutes,reason},deadline.Token);
                        await EnsureSuccess(result);response=new{ok=true};
                    }
                    else throw new InvalidDataException("Acción desconocida.");
                }
                await writer.WriteLineAsync(JsonSerializer.Serialize(response,JsonDefaults.Options).AsMemory(),deadline.Token);
            }
            catch(Exception e)
            {
                var message=e is HttpRequestException {StatusCode:null} or OperationCanceledException?"No se pudo contactar con Niduvia. Revisa la conexión e inténtalo de nuevo.":e.Message;
                try{await writer.WriteLineAsync(JsonSerializer.Serialize(new{error=message},JsonDefaults.Options));}catch{}
            }
        }
    }
    private object Status()
    {
        var now=DateTimeOffset.UtcNow;var active=!state.Revoked&&!string.IsNullOrEmpty(state.DeviceToken);
        var decision=active&&state.AccountEligible?PolicyEngine.Evaluate(state.Policy,now,state.Used(now),state.EffectiveBonus(now)):new Decision(false,"");
        if(!decision.Block)state.LockFailed=false;
        return new {enrolled=active,revoked=state.Revoked,child_name=state.ChildName,child_sid=state.ChildSid,policy_version=state.Policy.Version,applied_policy_version=state.AppliedPolicyVersion,last_sync=state.LastSync,last_error=state.UserMessage(),used_seconds=state.Used(now),remaining_seconds=Math.Max(0,(state.Policy.DailyLimitMinutes+state.EffectiveBonus(now))*60-state.Used(now)),blocked=decision.Block,reason=decision.Reason,hosts_active=state.HostsActive,rejected_events=state.RejectedEvents.Count};
    }
    internal object RecordSample(string callerSid,string app,int seconds,int sessionId,DateTimeOffset now,bool? lockSucceeded=null)
    {
        lock(gate)
        {
            // Recheck after acquiring the gate: enrollment may change while a pipe message is in flight.
            if(callerSid!=state.ChildSid)throw new UnauthorizedAccessException("La sesión ya no corresponde al perfil vinculado.");
            sessionLastSeen[sessionId]=now;
            if(lockSucceeded.HasValue)state.LockFailed=!lockSucceeded.Value;
            if(!state.Revoked&&state.AccountEligible&&state.DeviceToken!=""&&app!=""&&!IsUnmeteredApp(app))
            {
                var decision=PolicyEngine.Evaluate(state.Policy,now,state.Used(now),state.EffectiveBonus(now),app,state.AppUsed(app,now));
                if(!decision.Block&&seconds>0)state.AddUsage(app,Math.Clamp(seconds,0,10),now);
                // A storage failure must be visible, but cannot suppress a session-lock decision.
                if(now-lastSave>TimeSpan.FromSeconds(4))try{Save();}catch{}
            }
            return Status();
        }
    }
    private async Task<object> Enroll(JsonElement body,CancellationToken token)
    {
        var baseUrl=(body.GetProperty("api_base").GetString()??"").TrimEnd('/');
        if(!Uri.TryCreate(baseUrl,UriKind.Absolute,out var uri)||uri.Scheme!="https"||uri.UserInfo!=""||uri.Query!=""||uri.Fragment!="")throw new InvalidDataException("Utiliza la dirección HTTPS del panel de tu familia.");
        var childSid=body.GetProperty("child_sid").GetString()??"";
        var sid=new SecurityIdentifier(childSid);if(sid.AccountDomainSid==null)throw new InvalidDataException("Selecciona la cuenta Windows del menor.");
        _=sid.Translate(typeof(NTAccount));
        var adminAccount=Native.IsAdministratorAccount(childSid);
        if(adminAccount!=false)throw new InvalidDataException(adminAccount==true?"Esta cuenta es administradora. Selecciona una cuenta estándar para el menor.":"No se pudieron verificar los permisos de esa cuenta. Usa una cuenta local estándar de Windows.");
        AgentState previous;lock(gate){previous=state;if(state.PendingEvents.Count>0)throw new InvalidOperationException("Hay actividad pendiente de sincronizar. Conecta el equipo antes de volver a vincularlo.");}
        using var response=await http.PostAsJsonAsync(baseUrl+"/devices/enroll",new{code=body.GetProperty("code").GetString(),platform="windows",name=Environment.MachineName,agent_version=Program.Version,user_sid=childSid},JsonDefaults.Options,token);
        await EnsureSuccess(response,"enroll");using var json=JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));var root=json.RootElement;
        var next=new AgentState{ApiBase=baseUrl,DeviceToken=root.GetProperty("device_token").GetString()!,DeviceId=root.GetProperty("device_id").GetString()!,ChildSid=childSid,ChildName=root.GetProperty("child").GetProperty("name").GetString()??"",Policy=root.GetProperty("policy").Deserialize<Policy>(JsonDefaults.Options)??new(),LastSync=DateTimeOffset.UtcNow,AccountEligible=true};
        lock(gate){if(!ReferenceEquals(state,previous))throw new InvalidOperationException("La vinculación cambió mientras se procesaba. Usa un código nuevo.");ReplaceConfiguration(next);return Status();}
    }
    private async Task<HttpResponseMessage> Send(HttpMethod method,string path,object? body,CancellationToken token,AgentState? owner=null)
    {
        string url,bearer;lock(gate){owner??=state;url=owner.ApiBase+"/"+path;bearer=owner.DeviceToken;}
        using var request=new HttpRequestMessage(method,url);request.Headers.Authorization=new AuthenticationHeaderValue("Bearer",bearer);
        if(body!=null)request.Content=JsonContent.Create(body,options:JsonDefaults.Options);
        return await http.SendAsync(request,token);
    }
    private static async Task EnsureSuccess(HttpResponseMessage response,string context="")
    {
        if(response.IsSuccessStatusCode)return;
        // Do not echo server/proxy responses that could contain sensitive data.
        await Task.CompletedTask;
        var text=response.StatusCode switch
        {
            HttpStatusCode.Unauthorized=>"La autorización del dispositivo ya no es válida.",
            HttpStatusCode.Forbidden when context=="enroll"=>"El código es inválido, ya se utilizó o caducó. Genera uno nuevo para Windows.",
            HttpStatusCode.Conflict=>"La solicitud entra en conflicto con la configuración actual. Revisa el panel familiar.",
            HttpStatusCode.TooManyRequests=>"Se alcanzó el límite de solicitudes. Espera antes de volver a intentarlo.",
            HttpStatusCode.UnprocessableEntity=>"Los datos enviados no tienen el formato esperado. Actualiza NIDUVIA y revisa la configuración.",
            _=>$"El servidor rechazó la solicitud ({(int)response.StatusCode})."
        };
        throw new HttpRequestException(text,null,response.StatusCode);
    }
    private Task SyncLoop(CancellationToken token)
    {
        AgentState? attempted=null;
        return BackgroundLoop.Run(async t=>
        {
            lock(gate)attempted=state;
            if(attempted.DeviceToken!=""&&!attempted.Revoked)await Sync(t);
        },TimeSpan.FromSeconds(25),token,error=>
        {
            lock(gate)
            {
                if(!ReferenceEquals(state,attempted))return;
                if(error is HttpRequestException{StatusCode:HttpStatusCode.Unauthorized})
                {state.Revoked=true;state.LastError="Este dispositivo fue desvinculado. Vuelve a vincularlo desde una cuenta administradora.";hostsRevision="";}
                else state.LastError=error is HttpRequestException{StatusCode:not null}?error.Message:"No se pudo sincronizar con el panel. Se mantienen las últimas reglas recibidas y se reintentará automáticamente.";
                try{Save();}catch{}
            }
        });
    }
    internal async Task Sync(CancellationToken token)
    {
        AgentState owner;lock(gate)owner=state;
        Exception? uploadError=null;
        try
        {
            // Bounded catch-up work leaves time for policy updates and heartbeats.
            for(var attempt=0;attempt<4;attempt++)
            {
                AgentEvent[] batch;lock(gate){if(!ReferenceEquals(owner,state))return;batch=owner.PendingEvents.Take(40).ToArray();}
                if(batch.Length==0)break;
                using var uploaded=await Send(HttpMethod.Post,"agent/events",new{events=batch},token,owner);await EnsureSuccess(uploaded);
                var receipt=await uploaded.Content.ReadFromJsonAsync<UploadReceipt>(JsonDefaults.Options,token)??throw new InvalidDataException("Confirmación de actividad vacía.");
                lock(gate){if(!ReferenceEquals(owner,state))return;owner.Acknowledge(batch,receipt,DateTimeOffset.UtcNow);Save();}
            }
        }
        catch(OperationCanceledException)when(token.IsCancellationRequested){throw;}
        catch(HttpRequestException ex)when(ex.StatusCode==HttpStatusCode.Unauthorized){throw;}
        catch(Exception ex){uploadError=ex;}
        // Even a rejected event batch must not prevent a parent from changing rules.
        lock(gate)if(!ReferenceEquals(owner,state))return;
        using var response=await Send(HttpMethod.Get,"agent/policy",null,token,owner);await EnsureSuccess(response);
        using var json=JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));var root=json.RootElement;
        var policy=root.GetProperty("policy").Deserialize<Policy>(JsonDefaults.Options)??throw new InvalidDataException("Política vacía.");
        var childName=root.TryGetProperty("child",out var child)&&child.TryGetProperty("name",out var name)?name.GetString():null;
        var reported=root.TryGetProperty("usage_today_seconds",out var used)?used.GetInt32():0;
        var appsUsage=root.TryGetProperty("app_usage_today_seconds",out var apps)?apps.Deserialize<Dictionary<string,int>>(JsonDefaults.Options)??[]:[];
        var bonus=root.TryGetProperty("bonus_minutes",out var bonusValue)?bonusValue.GetInt32():0;
        var bonusGrants=root.TryGetProperty("bonus_grants",out var grants)?grants.Deserialize<List<BonusGrant>>(JsonDefaults.Options)??[]:null;
        object heartbeat;
        lock(gate)
        {
            if(!ReferenceEquals(owner,state))return;
            owner.ReconcilePolicy(policy,childName,reported,bonus,appsUsage,DateTimeOffset.UtcNow,bonusGrants);
            if(uploadError!=null)owner.LastError="Hay actividad pendiente de enviar; se reintentará. Las reglas del panel sí están actualizadas.";
            Save();
            var observed=owner.AppUsage.Values.SelectMany(d=>d.Keys).Distinct().Take(200).Select(a=>new{id=a+".exe",name=a}).ToArray();
            var status=owner.ProtectionError!=""||owner.LockFailed?"degraded":!owner.ChildSessionActive?"waiting_for_child":owner.ForegroundHealthy&&owner.HostsWarning==""?"protected":"degraded";
            heartbeat=new{agent_version=Program.Version,status,applied_policy_version=owner.AppliedPolicyVersion,permissions=new{service=true,foreground_monitor=owner.ForegroundHealthy,hosts_filter=owner.HostsActive,location=false},applications=observed};
        }
        using var heart=await Send(HttpMethod.Post,"agent/heartbeat",heartbeat,token,owner);await EnsureSuccess(heart);
    }
    private Task ProtectLoop(CancellationToken token)=>BackgroundLoop.Run(t=>
    {
        ApplyProtection(t);return Task.CompletedTask;
    },TimeSpan.FromSeconds(2),token,error=>
    {
        lock(gate){state.ProtectionError="No se pudieron aplicar todas las reglas locales. Revisa el diagnóstico del equipo.";state.AppliedPolicyVersion=0;}
    });
    private void ApplyProtection(CancellationToken token)
    {
        AgentState snapshot;lock(gate)snapshot=state;
        var bound=!snapshot.Revoked&&snapshot.DeviceToken!="";
        if(bound&&(checkedAccountSid!=snapshot.ChildSid||DateTimeOffset.UtcNow-accountCheckedAt>TimeSpan.FromMinutes(1)))
        {
            var isAdministrator=Native.IsAdministratorAccount(snapshot.ChildSid);
            lock(gate)
            {
                if(!ReferenceEquals(snapshot,state))return;
                if(isAdministrator.HasValue)state.AccountEligible=!isAdministrator.Value;
                accountWarning=isAdministrator.HasValue?"":"No se pudieron volver a verificar los permisos de la cuenta; se conserva la última comprobación local.";
                checkedAccountSid=snapshot.ChildSid;accountCheckedAt=DateTimeOffset.UtcNow;
            }
        }
        var active=bound&&snapshot.AccountEligible;
        var sessions=Native.Sessions().Where(s=>s.Active).ToArray();
        var childSessions=sessions.Where(s=>s.Sid==snapshot.ChildSid).ToArray();
        var errors=new List<string>();
        if(accountWarning!="")errors.Add(accountWarning);
        if(bound&&!snapshot.AccountEligible)errors.Add("La cuenta vinculada debe ser una cuenta estándar verificable. No se aplicaron restricciones a una cuenta administradora.");
        if(active)foreach(var session in childSessions)
        {
            token.ThrowIfCancellationRequested();
            bool launch;lock(gate)
            {
                if(!ReferenceEquals(snapshot,state))return;
                launch=DateTimeOffset.UtcNow-sessionLastSeen.GetValueOrDefault(session.Id)>TimeSpan.FromSeconds(15)&&DateTimeOffset.UtcNow-sessionLastLaunch.GetValueOrDefault(session.Id)>TimeSpan.FromSeconds(10);
            }
            if(launch)
            {
                if(!Native.LaunchCompanion(session.Id))errors.Add("No se pudo iniciar el monitor de la sesión infantil.");
                lock(gate)sessionLastLaunch[session.Id]=DateTimeOffset.UtcNow;
            }
            foreach(var process in Process.GetProcesses())using(process)
            {
                token.ThrowIfCancellationRequested();
                string app;
                try{if(process.SessionId!=session.Id||IsSystemApp(process.ProcessName))continue;app=PolicyEngine.AppKey(process.ProcessName);}
                catch(Exception e)when(e is System.ComponentModel.Win32Exception or InvalidOperationException or NotSupportedException){continue;}
                lock(gate)
                {
                    if(!ReferenceEquals(snapshot,state))return;
                    var blocked=state.Policy.BlockedApps.Any(a=>PolicyEngine.AppKey(a)==app)||state.Policy.AppLimits.Any(limit=>PolicyEngine.AppKey(limit.Key)==app&&state.AppUsed(app,DateTimeOffset.UtcNow)>=limit.Value*60L);
                    if(!blocked)continue;
                    try{process.Kill();}
                    catch(Exception e)when(e is System.ComponentModel.Win32Exception or InvalidOperationException or NotSupportedException){errors.Add("No se pudo cerrar una aplicación restringida.");continue;}
                    if(!lastBlocked.TryGetValue(app,out var last)||DateTimeOffset.UtcNow-last>TimeSpan.FromSeconds(30))
                    {state.PendingEvents.Add(new(){Type="blocked_app",AppName=app+".exe"});Save();lastBlocked[app]=DateTimeOffset.UtcNow;}
                }
            }
        }
        var filtering=active&&childSessions.Length>0&&sessions.All(s=>s.Sid==snapshot.ChildSid);
        var revision=$"{snapshot.Policy.Version}:{filtering}:{snapshot.DeviceId}";
        lock(gate)
        {
            if(!ReferenceEquals(snapshot,state))return;
            state.ChildSessionActive=active&&childSessions.Length>0;
            state.ForegroundHealthy=state.ChildSessionActive&&childSessions.All(s=>DateTimeOffset.UtcNow-sessionLastSeen.GetValueOrDefault(s.Id)<TimeSpan.FromSeconds(15));
            if(state.ChildSessionActive&&!state.ForegroundHealthy)errors.Add("El monitor infantil aún no confirma que esté activo.");
            state.ProtectionError=string.Join(" ",errors.Distinct());
            // Reconcile periodically as well as after policy/session changes, including after DNS recovery.
            if(revision!=hostsRevision||DateTimeOffset.UtcNow-lastHostsAttempt>TimeSpan.FromMinutes(1))
            {
                token.ThrowIfCancellationRequested();lastHostsAttempt=DateTimeOffset.UtcNow;
                var result=HostsFilter.Apply(snapshot.Policy,filtering,snapshot.ApiBase,token);
                state.HostsActive=result.Active;state.HostsWarning=result.Warning;
                state.AppliedPolicyVersion=result.Warning==""&&state.ProtectionError==""?snapshot.Policy.Version:0;
                if(storageReady)Save();hostsRevision=revision;
            }
            else state.AppliedPolicyVersion=state.HostsWarning==""&&state.ProtectionError==""?snapshot.Policy.Version:0;
        }
    }
    internal static bool IsUnmeteredApp(string name)=>new[]{"niduvia","idle","system","registry","csrss","wininit","winlogon","lsass","services","lockapp","logonui","consent","credentialuibroker"}.Contains(PolicyEngine.AppKey(name));
    internal static bool IsSystemApp(string name)=>new[]{"niduvia","idle","system","registry","svchost","csrss","wininit","winlogon","lsass","services","dwm","sihost","fontdrvhost","taskhostw","explorer","shellexperiencehost","startmenuexperiencehost","searchhost","lockapp","logonui","consent","credentialuibroker","securityhealthsystray","applicationframehost"}.Contains(PolicyEngine.AppKey(name));
}
