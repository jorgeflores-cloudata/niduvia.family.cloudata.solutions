using Niduvia.Core;
using Niduvia.Agent;
using System.Text.Json;
using System.Net;
using System.Net.Http.Json;
using System.Text;

var count=0;
void Check(bool value,string message){if(!value)throw new Exception(message);count++;}
var p=new Policy();
Check(PolicyEngine.IsBedtime(p,DateTimeOffset.Parse("2026-11-30T02:00:00Z")),"21:00 Lima starts bedtime");
Check(PolicyEngine.IsBedtime(p,DateTimeOffset.Parse("2026-11-30T10:00:00Z")),"Overnight window must include 05:00");
Check(!PolicyEngine.IsBedtime(p,DateTimeOffset.Parse("2026-11-30T12:00:00Z")),"07:00 Lima ends bedtime");
Check(PolicyEngine.Day(p,DateTimeOffset.Parse("2026-11-30T03:00:00Z"))=="2026-11-29","Local date boundary");
p.BedtimeStart=p.BedtimeEnd="00:00";
Check(!PolicyEngine.IsBedtime(p,DateTimeOffset.UtcNow),"Equal hours disable bedtime");
Check(!PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,7199,0).Block,"Before daily boundary");
Check(PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,7200,0).Block,"At daily boundary");
Check(!PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,7200,15).Block,"Approved bonus extends daily time");
p.Paused=true;Check(PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,0,100).Block,"Pause overrides bonus");p.Paused=false;
p.BlockedApps=["roblox.exe"];Check(PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,0,0,@"C:\Games\Roblox.EXE").Block,"Case-insensitive executable normalization");
p.AppLimits["chrome.exe"]=5;Check(PolicyEngine.Evaluate(p,DateTimeOffset.UtcNow,0,0,"chrome.exe",300).Block,"Per-app exact boundary");
Check(PolicyEngine.Domain("https://EXAMPLE.com/path") == "example.com","URL normalization");
Check(PolicyEngine.Domain("evil.com\n0.0.0.0 google.com")==null,"Reject hosts line injection");
Check(PolicyEngine.Domain("localhost")==null,"Reject local names");
p.BlockedDomains=["example.com","*.allowed.com"];p.AllowedDomains=["allowed.com"];var domains=PolicyEngine.Domains(p);
Check(domains.Contains("example.com")&&domains.Contains("www.example.com"),"Hosts exact and www forms");
Check(!domains.Contains("allowed.com"),"Allowlist precedence");
var roundtrip=JsonSerializer.Deserialize<Policy>(JsonSerializer.Serialize(p,JsonDefaults.Options),JsonDefaults.Options)!;
Check(roundtrip.AppLimits["chrome.exe"]==5,"Policy JSON uses compatible snake_case");
Check(PolicyEngine.EffectiveUsage(30,100,5)==105,"Other-device baseline plus local unsent");
Check(PolicyEngine.EffectiveUsage(105,105,0)==105,"Acknowledgment never doubles use");
Check(PolicyEngine.EffectiveUsage(30,105,0)==105,"Acknowledged usage survives restart");
Check(PolicyEngine.EffectiveUsage(120,105,0)==120,"Local durable floor prevents rollback");
Check(!JsonSerializer.Serialize(new {payload=(string?)null,duration_seconds=(int?)null},JsonDefaults.Options).Contains("null"),"Optional event null fields omitted");
var instant=DateTimeOffset.Parse("2026-11-30T18:00:00Z");var day=PolicyEngine.Day(p,instant);
var state=new AgentState {Policy=p,ServerDay=day,ServerUsage=100,BonusMinutes=15};
state.DailyUsage[day]=5;state.ServerAppUsage["chrome"]=100;state.AppUsage[day]=new(){["chrome"]=5};
state.PendingEvents.Add(new(){AppName="chrome.exe",DurationSeconds=5,OccurredAt=instant});
Check(state.Used(instant)==105&&state.AppUsed("chrome.exe",instant)==105,"Queued usage added once to server snapshot");
var eventId=state.PendingEvents[0].EventId;
state=JsonSerializer.Deserialize<AgentState>(JsonSerializer.Serialize(state,JsonDefaults.Options),JsonDefaults.Options)!;
Check(state.PendingEvents[0].EventId==eventId&&state.Used(instant)==105,"Reboot preserves idempotency ID and usage");
state.ServerUsage+=5;state.ServerAppUsage["chrome"]+=5;state.PendingEvents.Clear();
Check(state.Used(instant)==105&&state.AppUsed("chrome.exe",instant)==105,"Acknowledged events do not double count after flush");
Check(state.EffectiveBonus(instant)==15,"Same-day bonus applies");
Check(state.EffectiveBonus(instant.AddDays(1))==0,"Offline bonus expires at local midnight");
state.BonusGrants=[new(){Minutes=15,ExpiresAt=instant.AddMinutes(5)},new(){Minutes=10,ExpiresAt=instant.AddMinutes(20)}];
state.Policy.Timezone="Asia/Tokyo";
Check(state.EffectiveBonus(instant.AddMinutes(6))==10,"Bonus grants expire by absolute time after a timezone change while offline");
state.BonusGrants=[];Check(state.EffectiveBonus(instant)==0,"An explicit empty grant list clears earlier bonuses");
var midnight=DateTimeOffset.Parse("2026-12-01T05:00:03Z");
var crossing=new AgentState{Policy=new Policy{BedtimeStart="00:00",BedtimeEnd="00:00"}};
crossing.AddUsage("chrome.exe",5,midnight);
Check(crossing.DailyUsage["2026-11-30"]==2&&crossing.DailyUsage["2026-12-01"]==3,"Usage is split at local midnight, end exclusive");
Check(crossing.PendingEvents.Count==2&&crossing.Used(midnight)==3,"Midnight pending usage matches the local current-day counter");
var queued=new AgentState{Policy=new Policy{BedtimeStart="00:00",BedtimeEnd="00:00"},ServerDay=day,ServerUsage=100};
queued.AddUsage("chrome.exe",5,instant);
var sent=queued.PendingEvents.ToArray();
queued.Acknowledge(sent,new(){Accepted=1},instant);
queued.Acknowledge(sent,new(){Duplicates=1},instant);
Check(queued.ServerUsage==105,"Repeated acknowledgment cannot increment the same event twice");
queued.ReconcilePolicy(queued.Policy,null,105,0,new(){["chrome.exe"]=105},instant);
Check(queued.Used(instant)==105,"Authoritative snapshot replaces an acknowledgment estimate");
var rejected=new AgentState{Policy=new Policy{BedtimeStart="00:00",BedtimeEnd="00:00"}};
rejected.AddUsage("chrome.exe",5,instant);var rejectedBatch=rejected.PendingEvents.ToArray();
rejected.Acknowledge(rejectedBatch,new(){Rejected=[new(){EventId=rejectedBatch[0].EventId,Reason="timestamp_out_of_range"}]},instant);
Check(rejected.PendingEvents.Count==0&&rejected.RejectedEvents.Count==1&&rejected.ServerUsage==0,"Rejected event is retained separately and never counted as accepted");
Check(rejected.UserMessage().Contains("rechazó"),"Rejected event has a visible diagnostic");
var invalidAck=new AgentState();invalidAck.AddUsage("chrome.exe",5,instant);
var rejectedAck=false;try{invalidAck.Acknowledge(invalidAck.PendingEvents.ToArray(),new(){Accepted=99},instant);}catch(InvalidDataException){rejectedAck=true;}
Check(rejectedAck&&invalidAck.PendingEvents.Count==1,"Incomplete acknowledgment keeps the immutable queue");
var repeatedEstimate=new AgentState{Policy=new Policy(),ServerDay=day,ServerUsage=110};repeatedEstimate.DailyUsage[day]=5;
repeatedEstimate.ReconcilePolicy(repeatedEstimate.Policy,null,105,0,[],instant);
Check(repeatedEstimate.Used(instant)==105,"Server snapshot corrects an overestimate after a timeout");
var zoneChange=new AgentState{Policy=new Policy{Timezone="America/Lima"}};zoneChange.DailyUsage[day]=500;
zoneChange.ReconcilePolicy(new Policy{Timezone="Asia/Tokyo"},null,10,0,[],instant);
Check(zoneChange.DailyUsage.Count==0&&zoneChange.Used(instant)==10,"Changing timezone does not reuse counters from another local date");
var authoritativeDomains=PolicyEngine.Domains(new Policy{Version=2,BlockedCategories=["video"],EffectiveBlockedDomains=["youtube.com"]});
Check(authoritativeDomains.Contains("youtube.com")&&!authoritativeDomains.Contains("twitch.tv"),"Server category catalog is authoritative for enrolled devices");

var timeoutCalls=0;var recoveredErrors=0;
using(var life=new CancellationTokenSource(TimeSpan.FromSeconds(3)))
using(var timeoutClient=new HttpClient(new TestHandler(async (request,token)=>
{
    if(Interlocked.Increment(ref timeoutCalls)==1)await Task.Delay(Timeout.InfiniteTimeSpan,token);
    return new HttpResponseMessage(HttpStatusCode.OK);
})){Timeout=TimeSpan.FromMilliseconds(50)})
{
    await BackgroundLoop.Run(async token=>{using var reply=await timeoutClient.GetAsync("https://test.invalid",token);life.Cancel();},TimeSpan.FromMilliseconds(1),life.Token,_=>recoveredErrors++);
}
Check(timeoutCalls==2&&recoveredErrors==1,"A genuine HttpClient timeout does not kill the retry loop");

var entered=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
var release=new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
var oldState=new AgentState{DeviceToken="old-token",DeviceId="old",ChildName="Original",Policy=new(){Version=1}};
var newState=new AgentState{DeviceToken="new-token",DeviceId="new",ChildName="Nuevo",Policy=new(){Version=2}};
using(var delayedClient=new HttpClient(new TestHandler(async (request,token)=>
{
    Check(request.Headers.Authorization?.Parameter=="old-token","In-flight request keeps its original device credentials");
    entered.TrySetResult();await release.Task.WaitAsync(token);
    return new HttpResponseMessage(HttpStatusCode.OK){Content=JsonContent.Create(new{policy=new Policy{Version=99},child=new{name="Obsoleto"},usage_today_seconds=999,bonus_minutes=1,app_usage_today_seconds=new Dictionary<string,int>()},options:JsonDefaults.Options)};
})))
using(var service=new ProtectionService(oldState,delayedClient,_=>{}))
{
    var work=service.Sync(CancellationToken.None);await entered.Task.WaitAsync(TimeSpan.FromSeconds(2));service.ReplaceConfiguration(newState);release.SetResult();await work;
    Check(ReferenceEquals(service.Snapshot,newState)&&newState.Policy.Version==2&&newState.ChildName=="Nuevo","A prior device response cannot overwrite a new enrollment");
}

var owned=HostsDocument.Begin+"\n0.0.0.0 old.example\n"+HostsDocument.End+"\n";
Check(HostsDocument.WithoutOwnedBlocks("# original\n"+owned+owned)=="# original\n","All complete owned blocks are removed");
var malformed=false;try{HostsDocument.WithoutOwnedBlocks("# original\n"+HostsDocument.Begin+"\n");}catch(InvalidDataException){malformed=true;}
Check(malformed,"Malformed hosts block is rejected instead of truncating unrelated content");
var temporary=Path.Combine(Path.GetTempPath(),"niduvia-tests-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(temporary);
var hostsFile=Path.Combine(temporary,"hosts");
try
{
    var original=Encoding.UTF8.GetBytes("# comentario: niño\r\n127.0.0.1 localhost\r\n");File.WriteAllBytes(hostsFile,original);
    var hp=new Policy{SafeSearch=false,BlockedDomains=["example.com","family.cloudata.solutions"]};
    var result=HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>null);
    Check(result.Active&&File.ReadAllText(hostsFile).Contains("0.0.0.0 example.com"),"Test-file domain filter is actually written");
    Check(!File.ReadAllText(hostsFile).Contains("0.0.0.0 family.cloudata.solutions"),"Control API is excluded from blocking");
    HostsFilter.ApplyToFile(hostsFile,hp,false,"https://family.cloudata.solutions/niduvia/api",_=>null);
    Check(File.ReadAllBytes(hostsFile).SequenceEqual(original),"Removing rules preserves original UTF-8 comment bytes");
    using var cancelled=new CancellationTokenSource();cancelled.Cancel();var cancelledWrite=false;
    try{HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>null,cancelled.Token);}catch(OperationCanceledException){cancelledWrite=true;}
    Check(cancelledWrite&&File.ReadAllBytes(hostsFile).SequenceEqual(original),"Shutdown cancellation prevents a hosts write");
    hp.SafeSearch=true;
    var offlineResult=HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>null);
    Check(!offlineResult.Active&&offlineResult.Warning!="","DNS failure cannot report full filtering active");
    var onlineResult=HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>IPAddress.Parse("203.0.113.10"));
    Check(onlineResult.Active&&File.ReadAllText(hostsFile).Contains("203.0.113.10 www.google.com"),"Unchanged policy can be retried successfully after DNS recovery");
    File.WriteAllBytes(hostsFile,original);using var interrupted=new CancellationTokenSource();var interruptedWrite=false;
    try{HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>{interrupted.Cancel();return IPAddress.Parse("203.0.113.10");},interrupted.Token);}catch(OperationCanceledException){interruptedWrite=true;}
    Check(interruptedWrite&&File.ReadAllBytes(hostsFile).SequenceEqual(original),"Cancellation during DNS preparation prevents a late write after service shutdown");
    File.WriteAllText(hostsFile,"10.0.0.1 example.com\n");hp.SafeSearch=false;
    var conflict=HostsFilter.ApplyToFile(hostsFile,hp,true,"https://family.cloudata.solutions/niduvia/api",_=>null);
    Check(!conflict.Active&&File.ReadAllText(hostsFile).StartsWith("10.0.0.1 example.com"),"Existing conflicting entries are preserved and reported");
}
finally
{
    File.Delete(hostsFile);
    for(var retry=0;;retry++)try{Directory.Delete(temporary);break;}catch(IOException)when(retry<5){await Task.Delay(50);}
}
var stateCleaned=false;var cleanupResult=Niduvia.Agent.Program.RunCleanup(()=>{},()=>throw new IOException("test hosts failure"),()=>stateCleaned=true,_=>{});
Check(cleanupResult==1&&stateCleaned,"Cleanup reports failure but still removes device state independently");
var sampleNow=DateTimeOffset.UtcNow;
var fullDiskState=new AgentState{DeviceToken="test-token",ChildSid="child-A",Policy=new Policy{DailyLimitMinutes=1,BedtimeStart="00:00",BedtimeEnd="00:00"}};
fullDiskState.DailyUsage[PolicyEngine.Day(fullDiskState.Policy,sampleNow)]=59;
using(var fullDiskClient=new HttpClient(new TestHandler((_,_)=>throw new InvalidOperationException("Not used"))))
using(var fullDiskService=new ProtectionService(fullDiskState,fullDiskClient,_=>throw new IOException("Disk full")))
{
    var sample=JsonSerializer.SerializeToElement(fullDiskService.RecordSample("child-A","chrome.exe",5,1,sampleNow),JsonDefaults.Options);
    Check(sample.GetProperty("blocked").GetBoolean()&&sample.GetProperty("last_error").GetString()!.Contains("guardar"),"Storage failure still returns the lock decision and a visible error");
    var staleSampleDenied=false;try{fullDiskService.RecordSample("old-child","chrome.exe",5,1,sampleNow);}catch(UnauthorizedAccessException){staleSampleDenied=true;}
    Check(staleSampleDenied,"A sample from a prior enrollment cannot count against the new child");
}
if(args.Length>0)
{
    var administratorSid=args[0];
    Check(Native.IsAdministratorAccount(administratorSid)==true,"Windows identifies the test account as an administrator");
    var disabledState=JsonSerializer.Serialize(new{device_token="existing",child_sid=administratorSid,account_eligible=false,policy=new Policy{Paused=true}},JsonDefaults.Options);
    var existing=JsonSerializer.Deserialize<AgentState>(disabledState,JsonDefaults.Options)!;
    using var enrollmentHttp=new HttpClient(new TestHandler(async(request,token)=>
    {
        Check(request.RequestUri!.AbsolutePath=="/niduvia/api/devices/enroll","Administrator enrollment uses the existing device API");
        using var submitted=JsonDocument.Parse(await request.Content!.ReadAsStringAsync(token));
        Check(submitted.RootElement.GetProperty("user_sid").GetString()==administratorSid,"The selected administrator SID is sent with enrollment");
        return new HttpResponseMessage(HttpStatusCode.Created){Content=JsonContent.Create(new{device_token="pilot",device_id="device",child=new{name="Prueba"},policy=new Policy{Paused=true}},options:JsonDefaults.Options)};
    }));
    AgentState? saved=null;
    using var administratorService=new ProtectionService(existing,enrollmentHttp,next=>saved=next);
    var restored=JsonSerializer.SerializeToElement(administratorService.RecordSample(administratorSid,"notepad.exe",5,1,sampleNow),JsonDefaults.Options);
    Check(restored.GetProperty("blocked").GetBoolean(),"An existing link applies rules after upgrading from a previously ineligible state");
    var payload=JsonSerializer.SerializeToElement(new{api_base="https://test.invalid/niduvia/api",code="TEST",child_sid=administratorSid});
    var result=JsonSerializer.SerializeToElement(await administratorService.Enroll(payload,CancellationToken.None),JsonDefaults.Options);
    Check(saved?.ChildSid==administratorSid&&result.GetProperty("enrolled").GetBoolean()&&result.GetProperty("blocked").GetBoolean(),"A Windows administrator account enrolls, persists and receives the same policy decision");
}
var durableOld=new AgentState{DeviceId="old"};using(var failedStoreClient=new HttpClient(new TestHandler((_,_)=>throw new InvalidOperationException("Not used"))))
using(var failedStoreService=new ProtectionService(durableOld,failedStoreClient,_=>throw new IOException("Disk full")))
{
    var persistFailed=false;try{failedStoreService.ReplaceConfiguration(new(){DeviceId="replacement"});}catch(IOException){persistFailed=true;}
    Check(persistFailed&&ReferenceEquals(failedStoreService.Snapshot,durableOld),"Failed persistence cannot replace the enrolled state in memory");
}
var commandsAfterRejectedUpload=false;var honestCapabilities=false;
var pendingState=new AgentState{DeviceToken="test-token",Policy=new Policy{Version=1}};pendingState.AddUsage("chrome.exe",5,instant);
using(var rejectedClient=new HttpClient(new TestHandler(async(request,token)=>
{
    if(request.RequestUri!.AbsolutePath.EndsWith("/events"))return new HttpResponseMessage(HttpStatusCode.UnprocessableEntity);
    if(request.RequestUri.AbsolutePath.EndsWith("/policy"))
    {
        commandsAfterRejectedUpload=true;
        return new HttpResponseMessage(HttpStatusCode.OK){Content=JsonContent.Create(new{policy=new Policy{Version=2,Paused=true},child=new{name="Test"},usage_today_seconds=0,bonus_minutes=0,bonus_grants=Array.Empty<BonusGrant>(),app_usage_today_seconds=new Dictionary<string,int>()},options:JsonDefaults.Options)};
    }
    using var heartbeat=JsonDocument.Parse(await request.Content!.ReadAsStringAsync(token));
    honestCapabilities=!heartbeat.RootElement.GetProperty("permissions").GetProperty("foreground_monitor").GetBoolean()&&heartbeat.RootElement.GetProperty("status").GetString()!="protected";
    return new HttpResponseMessage(HttpStatusCode.OK);
})))
using(var pendingService=new ProtectionService(pendingState,rejectedClient,_=>{}))
{
    await pendingService.Sync(CancellationToken.None);
    Check(commandsAfterRejectedUpload&&pendingState.Policy.Paused&&pendingState.PendingEvents.Count==1,"An invalid event batch never prevents new parent rules or discards its events");
    Check(honestCapabilities,"Heartbeat never asserts a missing foreground monitor is active");
}
await UpdateCheckerTests.Run(Check);
NativeOwnershipTests.Run(Check);
Console.WriteLine($"NIDUVIA policy tests: {count} passed.");

sealed class TestHandler(Func<HttpRequestMessage,CancellationToken,Task<HttpResponseMessage>> action):HttpMessageHandler
{
    protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken cancellationToken)=>action(request,cancellationToken);
}
