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
    private readonly HttpClient http=new(){Timeout=TimeSpan.FromSeconds(8)};
    private readonly Dictionary<string,DateTimeOffset> lastBlocked=[];
    private readonly Dictionary<int,DateTimeOffset> sessionLastSeen=[];
    private readonly Dictionary<int,DateTimeOffset> sessionLastLaunch=[];
    private AgentState state=new();
    private string hostsRevision="";
    private DateTimeOffset lastSave=DateTimeOffset.MinValue;
    public ProtectionService(){ServiceName="Niduvia";CanStop=true;AutoLog=true;}
    protected override void OnStart(string[] args)
    {
        try {state=ProtectedStore.Load();}catch(Exception e){state.LastError="No se pudo leer la configuración: "+e.Message;}
        _=Task.Run(()=>Listen(stop.Token));_=Task.Run(()=>ProtectLoop(stop.Token));_=Task.Run(()=>SyncLoop(stop.Token));
    }
    protected override void OnStop()
    {
        stop.Cancel();lock(gate){try{Save();}catch{}try{HostsFilter.Clear();}catch{}}
    }
    private void Save(){ProtectedStore.Save(state);lastSave=DateTimeOffset.UtcNow;}
    private async Task Listen(CancellationToken token)
    {
        while(!token.IsCancellationRequested)
        {
            var security=new PipeSecurity();
            security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.AuthenticatedUserSid,null),PipeAccessRights.ReadWrite,AccessControlType.Allow));
            security.AddAccessRule(new PipeAccessRule(new SecurityIdentifier(WellKnownSidType.LocalSystemSid,null),PipeAccessRights.FullControl,AccessControlType.Allow));
            var pipe=NamedPipeServerStreamAcl.Create(PipeClient.PipeName,PipeDirection.InOut,8,PipeTransmissionMode.Byte,PipeOptions.Asynchronous,4096,4096,security);
            try{await pipe.WaitForConnectionAsync(token);_=Task.Run(()=>HandlePipe(pipe,token),CancellationToken.None);}catch{pipe.Dispose();if(token.IsCancellationRequested)return;await Task.Delay(500,token);}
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
                    lock(gate){state=new();Save();hostsRevision="";HostsFilter.Clear();}response=new{ok=true};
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
                        var idle=body.GetProperty("idle_seconds").GetInt32();
                        lock(gate)
                        {
                            sessionLastSeen[client.SessionId]=now;
                            if(!state.Revoked && !string.IsNullOrEmpty(state.DeviceToken) && app!="" && !IsSystemApp(app))
                            {
                                // Count unlocked foreground use, including video/reading without keyboard input.
                                // Lock screen and unrelated Windows accounts never contribute.
                                var decision=PolicyEngine.Evaluate(state.Policy,now,state.Used(now),state.EffectiveBonus(now),app,state.AppUsed(app,now));
                                if(!decision.Block && seconds>0)state.AddUsage(app,seconds,now);
                                if(now-lastSave>TimeSpan.FromSeconds(4))Save();
                            }
                            response=Status();
                        }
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
                try{await writer.WriteLineAsync(JsonSerializer.Serialize(new{error=e is HttpRequestException?"No se pudo contactar con Niduvia. Revisa la conexión.":e.Message},JsonDefaults.Options));}catch{}
            }
        }
    }
    private object Status()
    {
        var now=DateTimeOffset.UtcNow;var active=!state.Revoked&&!string.IsNullOrEmpty(state.DeviceToken);
        var decision=active?PolicyEngine.Evaluate(state.Policy,now,state.Used(now),state.EffectiveBonus(now)):new Decision(false,"");
        return new {enrolled=active,revoked=state.Revoked,child_name=state.ChildName,child_sid=state.ChildSid,policy_version=state.Policy.Version,last_sync=state.LastSync,last_error=string.Join(" ",new[]{state.LastError,state.HostsWarning}.Where(x=>x!="")),used_seconds=state.Used(now),remaining_seconds=Math.Max(0,(state.Policy.DailyLimitMinutes+state.EffectiveBonus(now))*60-state.Used(now)),blocked=decision.Block,reason=decision.Reason,hosts_active=state.HostsActive};
    }
    private async Task<object> Enroll(JsonElement body,CancellationToken token)
    {
        var baseUrl=(body.GetProperty("api_base").GetString()??"").TrimEnd('/');
        if(!Uri.TryCreate(baseUrl,UriKind.Absolute,out var uri)||uri.Scheme!="https"||uri.UserInfo!=""||uri.Query!=""||uri.Fragment!="")throw new InvalidDataException("Utiliza la dirección HTTPS del panel de tu familia.");
        var childSid=body.GetProperty("child_sid").GetString()??"";
        var sid=new SecurityIdentifier(childSid);if(sid.AccountDomainSid==null)throw new InvalidDataException("Selecciona la cuenta Windows del menor.");
        _=sid.Translate(typeof(NTAccount));
        lock(gate)if(state.PendingEvents.Count>0)throw new InvalidOperationException("Hay actividad pendiente de sincronizar. Conecta el equipo antes de volver a vincularlo.");
        using var response=await http.PostAsJsonAsync(baseUrl+"/devices/enroll",new{code=body.GetProperty("code").GetString(),platform="windows",name=Environment.MachineName,agent_version=Program.Version,user_sid=childSid},JsonDefaults.Options,token);
        await EnsureSuccess(response);using var json=JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));var root=json.RootElement;
        var next=new AgentState{ApiBase=baseUrl,DeviceToken=root.GetProperty("device_token").GetString()!,DeviceId=root.GetProperty("device_id").GetString()!,ChildSid=childSid,ChildName=root.GetProperty("child").GetProperty("name").GetString()??"",Policy=root.GetProperty("policy").Deserialize<Policy>(JsonDefaults.Options)??new(),LastSync=DateTimeOffset.UtcNow};
        lock(gate){state=next;Save();hostsRevision="";return Status();}
    }
    private async Task<HttpResponseMessage> Send(HttpMethod method,string path,object? body,CancellationToken token)
    {
        string url,bearer;lock(gate){url=state.ApiBase+"/"+path;bearer=state.DeviceToken;}
        using var request=new HttpRequestMessage(method,url);request.Headers.Authorization=new AuthenticationHeaderValue("Bearer",bearer);
        if(body!=null)request.Content=JsonContent.Create(body,options:JsonDefaults.Options);
        return await http.SendAsync(request,token);
    }
    private static async Task EnsureSuccess(HttpResponseMessage response)
    {
        if(response.IsSuccessStatusCode)return;
        // Do not echo server/proxy responses that could contain sensitive data.
        await Task.CompletedTask;
        throw new HttpRequestException(response.StatusCode==HttpStatusCode.Unauthorized?"Código o autorización inválidos.":$"El servidor rechazó la solicitud ({(int)response.StatusCode}).",null,response.StatusCode);
    }
    private async Task SyncLoop(CancellationToken token)
    {
        while(!token.IsCancellationRequested)
        {
            try
            {
                bool enabled;lock(gate)enabled=state.DeviceToken!=""&&!state.Revoked;
                if(enabled)await Sync(token);
            }
            catch(HttpRequestException e)when(e.StatusCode==HttpStatusCode.Unauthorized)
            {lock(gate){state.Revoked=true;state.LastError="Este dispositivo fue desvinculado. Vuelve a vincularlo desde una cuenta administradora.";Save();hostsRevision="";}}
            catch(Exception e)when(e is not OperationCanceledException)
            {lock(gate){state.LastError="Sin conexión al panel. Se mantienen las últimas reglas recibidas.";try{Save();}catch{}}}
            try{await Task.Delay(TimeSpan.FromSeconds(25),token);}catch(OperationCanceledException){break;}
        }
    }
    private async Task Sync(CancellationToken token)
    {
        // Flush immutable IDs first. An ambiguous network result never removes the queue.
        AgentEvent[] batch;lock(gate)batch=state.PendingEvents.Take(40).ToArray();
        if(batch.Length>0)
        {
            using var uploaded=await Send(HttpMethod.Post,"agent/events",new{events=batch},token);await EnsureSuccess(uploaded);
            lock(gate)
            {
                var ids=batch.Select(e=>e.EventId).ToHashSet();
                var today=PolicyEngine.Day(state.Policy,DateTimeOffset.UtcNow);
                if(state.ServerDay!=today){state.ServerDay=today;state.ServerUsage=0;state.ServerAppUsage.Clear();}
                state.ServerUsage+=state.PendingEvents.Where(e=>ids.Contains(e.EventId)&&e.Type=="usage"&&PolicyEngine.Day(state.Policy,e.OccurredAt)==today).Sum(e=>e.DurationSeconds??0);
                foreach(var e in state.PendingEvents.Where(e=>ids.Contains(e.EventId)&&e.Type=="usage"&&PolicyEngine.Day(state.Policy,e.OccurredAt)==today)) {var key=PolicyEngine.AppKey(e.AppName);state.ServerAppUsage[key]=state.ServerAppUsage.GetValueOrDefault(key)+(e.DurationSeconds??0);}
                state.PendingEvents.RemoveAll(e=>ids.Contains(e.EventId));Save();
            }
        }
        using var response=await Send(HttpMethod.Get,"agent/policy",null,token);await EnsureSuccess(response);
        using var json=JsonDocument.Parse(await response.Content.ReadAsStringAsync(token));var root=json.RootElement;
        lock(gate)
        {
            state.Policy=root.GetProperty("policy").Deserialize<Policy>(JsonDefaults.Options)??state.Policy;
            if(root.TryGetProperty("child",out var child)&&child.TryGetProperty("name",out var name))state.ChildName=name.GetString()??state.ChildName;
            var today=PolicyEngine.Day(state.Policy,DateTimeOffset.UtcNow);var reported=root.TryGetProperty("usage_today_seconds",out var used)?used.GetInt32():0;
            if(state.ServerDay!=today)state.ServerAppUsage.Clear();
            state.ServerUsage=state.ServerDay==today?Math.Max(state.ServerUsage,reported):reported;state.ServerDay=today;
            if(root.TryGetProperty("app_usage_today_seconds",out var appsUsage))foreach(var item in appsUsage.EnumerateObject()){var key=PolicyEngine.AppKey(item.Name);state.ServerAppUsage[key]=Math.Max(state.ServerAppUsage.GetValueOrDefault(key),item.Value.GetInt32());}
            state.BonusMinutes=root.TryGetProperty("bonus_minutes",out var bonus)?bonus.GetInt32():0;
            state.LastSync=DateTimeOffset.UtcNow;state.LastError="";Save();
        }
        object heartbeat;
        lock(gate)
        {
            var apps=state.AppUsage.Values.SelectMany(d=>d.Keys).Distinct().Take(200).Select(a=>new{id=a+".exe",name=a}).ToArray();
            heartbeat=new{agent_version=Program.Version,status="protected",applied_policy_version=state.AppliedPolicyVersion,permissions=new{service=true,foreground_monitor=true,hosts_filter=state.HostsActive,location=false},applications=apps};
        }
        using var heart=await Send(HttpMethod.Post,"agent/heartbeat",heartbeat,token);await EnsureSuccess(heart);
    }
    private async Task ProtectLoop(CancellationToken token)
    {
        while(!token.IsCancellationRequested)
        {
            try
            {
                AgentState snapshot;lock(gate)snapshot=state;
                var active=!snapshot.Revoked&&snapshot.DeviceToken!="";
                var sessions=Native.Sessions().Where(s=>s.Active).ToArray();
                var childSessions=sessions.Where(s=>s.Sid==snapshot.ChildSid).ToArray();
                if(active)foreach(var session in childSessions)
                {
                    bool launch;lock(gate)launch=DateTimeOffset.UtcNow-sessionLastSeen.GetValueOrDefault(session.Id)>TimeSpan.FromSeconds(15)&&DateTimeOffset.UtcNow-sessionLastLaunch.GetValueOrDefault(session.Id)>TimeSpan.FromSeconds(10);
                    if(launch){Native.LaunchCompanion(session.Id);lock(gate)sessionLastLaunch[session.Id]=DateTimeOffset.UtcNow;}
                    foreach(var process in Process.GetProcesses())using(process)
                    {
                        try
                        {
                            if(process.SessionId!=session.Id||IsSystemApp(process.ProcessName))continue;
                            var app=PolicyEngine.AppKey(process.ProcessName);bool blocked;
                            lock(gate)
                            {
                                blocked=state.Policy.BlockedApps.Any(a=>PolicyEngine.AppKey(a)==app);
                                foreach(var limit in state.Policy.AppLimits)if(PolicyEngine.AppKey(limit.Key)==app&&state.AppUsed(app,DateTimeOffset.UtcNow)>=limit.Value*60L)blocked=true;
                            }
                            if(!blocked)continue;
                            process.Kill();
                            if(!lastBlocked.TryGetValue(app,out var last)||DateTimeOffset.UtcNow-last>TimeSpan.FromSeconds(30))
                            {lock(gate){state.PendingEvents.Add(new(){Type="blocked_app",AppName=app+".exe"});Save();}lastBlocked[app]=DateTimeOffset.UtcNow;}
                        }catch(Exception e)when(e is System.ComponentModel.Win32Exception or InvalidOperationException or NotSupportedException){}
                    }
                }
                // The hosts file is system-wide: never apply it while another active user is present.
                var filtering=active&&childSessions.Length>0&&sessions.All(s=>s.Sid==snapshot.ChildSid);
                var revision=$"{snapshot.Policy.Version}:{filtering}:{snapshot.DeviceId}";
                if(revision!=hostsRevision)
                {
                    var result=HostsFilter.Apply(snapshot.Policy,filtering,snapshot.ApiBase);
                    lock(gate){state.HostsActive=result.Active;state.HostsWarning=result.Warning;state.AppliedPolicyVersion=result.Warning==""?snapshot.Policy.Version:0;Save();}hostsRevision=revision;
                }
            }
            catch(Exception e)when(e is not OperationCanceledException)
            {lock(gate){state.LastError="No se pudieron aplicar todas las reglas locales. Revisa el diagnóstico del equipo.";}}
            try{await Task.Delay(TimeSpan.FromSeconds(2),token);}catch(OperationCanceledException){break;}
        }
    }
    internal static bool IsSystemApp(string name)=>new[]{"niduvia","idle","system","registry","svchost","csrss","wininit","winlogon","lsass","services","dwm","sihost","fontdrvhost","taskhostw","explorer","shellexperiencehost","startmenuexperiencehost","searchhost","lockapp","logonui","consent","credentialuibroker","securityhealthsystray","applicationframehost"}.Contains(PolicyEngine.AppKey(name));
}
