using Niduvia.Core;
using System.Runtime.InteropServices;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text.Json;

namespace Niduvia.Agent;

public sealed class AgentEvent
{
    public string EventId { get; set; } = Guid.NewGuid().ToString();
    public string Type { get; set; } = "usage";
    public DateTimeOffset OccurredAt { get; set; } = DateTimeOffset.UtcNow;
    public string? AppName { get; set; }
    public int? DurationSeconds { get; set; }
    public Dictionary<string,object>? Payload { get; set; }
}
public sealed class RejectedEvent
{
    public AgentEvent Event { get; set; } = new();
    public string Reason { get; set; } = "";
}
public sealed class UploadRejection
{
    public string EventId { get; set; } = "";
    public string Reason { get; set; } = "";
}
public sealed class UploadReceipt
{
    public int Accepted { get; set; }
    public int Duplicates { get; set; }
    public List<UploadRejection> Rejected { get; set; } = [];
}
public sealed class BonusGrant
{
    public int Minutes { get; set; }
    public DateTimeOffset ExpiresAt { get; set; }
}
public sealed class AgentState
{
    public string ApiBase { get; set; } = "https://family.cloudata.solutions/niduvia/api";
    public string DeviceToken { get; set; } = "";
    public string DeviceId { get; set; } = "";
    public string ChildName { get; set; } = "";
    public string ChildSid { get; set; } = "";
    public Policy Policy { get; set; } = new();
    public int BonusMinutes { get; set; }
    public List<BonusGrant>? BonusGrants { get; set; }
    public string ServerDay { get; set; } = "";
    public int ServerUsage { get; set; }
    public Dictionary<string,int> ServerAppUsage { get; set; } = [];
    public Dictionary<string,int> DailyUsage { get; set; } = [];
    public Dictionary<string,Dictionary<string,int>> AppUsage { get; set; } = [];
    public List<AgentEvent> PendingEvents { get; set; } = [];
    public List<RejectedEvent> RejectedEvents { get; set; } = [];
    public DateTimeOffset? LastSync { get; set; }
    public string LastError { get; set; } = "";
    public string StorageError { get; set; } = "";
    public string ProtectionError { get; set; } = "";
    public bool Revoked { get; set; }
    public bool HostsActive { get; set; }
    public string HostsWarning { get; set; } = "";
    public int AppliedPolicyVersion { get; set; }
    public bool ChildSessionActive { get; set; }
    public bool ForegroundHealthy { get; set; }
    internal bool IsEnrolled => !Revoked && !string.IsNullOrEmpty(DeviceToken) && !string.IsNullOrEmpty(ChildSid);
    public bool LockFailed { get; set; }
    public string UserMessage()=>string.Join(" ",new[]{LastError,StorageError,ProtectionError,HostsWarning,LockFailed?"Windows no confirmó el bloqueo de la sesión infantil.":"",RejectedEvents.Count>0?$"Hay {RejectedEvents.Count} registros que el servidor rechazó. Se conservaron localmente para revisión.":""}.Where(x=>x!="").Distinct());
    public int EffectiveBonus(DateTimeOffset now)=>BonusGrants!=null?BonusGrants.Where(g=>g.ExpiresAt>now).Sum(g=>Math.Max(0,g.Minutes)):ServerDay==PolicyEngine.Day(Policy,now)?BonusMinutes:0;
    public int Used(DateTimeOffset now)
    {
        var day = PolicyEngine.Day(Policy,now);
        var pending = PendingEvents.Where(e=>e.Type=="usage").Sum(e=>PolicyEngine.UsageForDay(Policy,e.OccurredAt,e.DurationSeconds??0,day));
        return PolicyEngine.EffectiveUsage(DailyUsage.GetValueOrDefault(day),ServerDay==day?ServerUsage:0,pending);
    }
    public int AppUsed(string app,DateTimeOffset now)
    {
        var day=PolicyEngine.Day(Policy,now);var key=PolicyEngine.AppKey(app);
        var local=AppUsage.GetValueOrDefault(day)?.GetValueOrDefault(key)??0;
        var server=ServerDay==day?ServerAppUsage.GetValueOrDefault(key):0;
        var pending=PendingEvents.Where(e=>e.Type=="usage"&&PolicyEngine.AppKey(e.AppName)==key).Sum(e=>PolicyEngine.UsageForDay(Policy,e.OccurredAt,e.DurationSeconds??0,day));
        return PolicyEngine.EffectiveUsage(local,server,pending);
    }
    public void AddUsage(string app,int seconds,DateTimeOffset now)
    {
        var day=PolicyEngine.Day(Policy,now);var key=PolicyEngine.AppKey(app);
        foreach(var slice in PolicyEngine.SplitUsage(Policy,now,seconds))
        {
            DailyUsage[slice.Day]=DailyUsage.GetValueOrDefault(slice.Day)+slice.Seconds;
            if(!AppUsage.ContainsKey(slice.Day))AppUsage[slice.Day]=[];
            AppUsage[slice.Day][key]=AppUsage[slice.Day].GetValueOrDefault(key)+slice.Seconds;
            PendingEvents.Add(new(){AppName=app,DurationSeconds=slice.Seconds,OccurredAt=slice.End});
        }
        // Keep local daily counters for 35 days; queued unsent events remain until acknowledged.
        foreach(var old in DailyUsage.Keys.Where(d=>string.CompareOrdinal(d,day)<0).Order().Take(Math.Max(0,DailyUsage.Count-35)).ToArray()) { DailyUsage.Remove(old); AppUsage.Remove(old); }
    }
    public void Acknowledge(IReadOnlyList<AgentEvent> sent,UploadReceipt receipt,DateTimeOffset now)
    {
        var ids=sent.Select(e=>e.EventId).ToHashSet(StringComparer.Ordinal);
        var rejected=receipt.Rejected.ToDictionary(e=>e.EventId,e=>e.Reason,StringComparer.Ordinal);
        if(rejected.Keys.Any(id=>!ids.Contains(id))||receipt.Accepted<0||receipt.Duplicates<0||receipt.Accepted+receipt.Duplicates+rejected.Count!=sent.Count)
            throw new InvalidDataException("Confirmación de actividad incompleta. Se conservaron los registros pendientes.");
        var day=PolicyEngine.Day(Policy,now);
        if(ServerDay!=day){ServerDay=day;ServerUsage=0;ServerAppUsage.Clear();}
        foreach(var e in PendingEvents.Where(e=>ids.Contains(e.EventId)).ToArray())
        {
            if(rejected.TryGetValue(e.EventId,out var reason))RejectedEvents.Add(new(){Event=e,Reason=reason});
            else if(e.Type=="usage")
            {
                var duration=PolicyEngine.UsageForDay(Policy,e.OccurredAt,e.DurationSeconds??0,day);
                ServerUsage+=duration;var key=PolicyEngine.AppKey(e.AppName);ServerAppUsage[key]=ServerAppUsage.GetValueOrDefault(key)+duration;
            }
        }
        PendingEvents.RemoveAll(e=>ids.Contains(e.EventId));
    }
    public void ReconcilePolicy(Policy incoming,string? name,int serverUsage,int bonus,Dictionary<string,int> appUsage,DateTimeOffset now,List<BonusGrant>? bonusGrants=null)
    {
        if(incoming.Timezone!=Policy.Timezone){DailyUsage.Clear();AppUsage.Clear();}
        Policy=incoming;if(name!=null)ChildName=name;
        ServerDay=PolicyEngine.Day(Policy,now);
        // An authoritative snapshot must replace the estimate. Math.Max would retain
        // duplicate estimates after a timed-out upload accepted by the server.
        ServerUsage=Math.Max(0,serverUsage);ServerAppUsage=appUsage.GroupBy(x=>PolicyEngine.AppKey(x.Key)).ToDictionary(g=>g.Key,g=>Math.Max(0,g.Max(x=>x.Value)));
        BonusMinutes=Math.Max(0,bonus);BonusGrants=bonusGrants;LastSync=now;LastError="";
    }
}

internal static class ProtectedStore
{
    public static string Folder => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData),"Niduvia");
    public static string PathName => Path.Combine(Folder,"agent-state.bin");
    public static AgentState Load()
    {
        PrepareDirectory();
        if (!File.Exists(PathName)) return new();
        if((File.GetAttributes(PathName)&FileAttributes.ReparsePoint)!=0)throw new InvalidDataException("Archivo de estado no válido.");
        return JsonSerializer.Deserialize<AgentState>(Unprotect(File.ReadAllBytes(PathName)),JsonDefaults.Options)??new();
    }
    public static void Save(AgentState state)
    {
        PrepareDirectory();
        var temp=PathName+".new";
        if(File.Exists(temp)&&(File.GetAttributes(temp)&FileAttributes.ReparsePoint)!=0)throw new InvalidDataException("Archivo temporal no válido.");
        var bytes=Protect(JsonSerializer.SerializeToUtf8Bytes(state,JsonDefaults.Options));
        using(var stream=new FileStream(temp,FileMode.Create,FileAccess.Write,FileShare.None,4096,FileOptions.WriteThrough))
        {stream.Write(bytes);stream.Flush(true);}
        File.Move(temp,PathName,true);
    }
    private static void PrepareDirectory()
    {
        var directory=Directory.CreateDirectory(Folder);
        if((directory.Attributes&FileAttributes.ReparsePoint)!=0)throw new InvalidDataException("La carpeta de estado no puede ser un enlace.");
        var owner=directory.GetAccessControl().GetOwner(typeof(SecurityIdentifier));
        var system=new SecurityIdentifier(WellKnownSidType.LocalSystemSid,null);var admins=new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid,null);
        if(!system.Equals(owner)&&!admins.Equals(owner))throw new UnauthorizedAccessException("La carpeta de estado no pertenece al sistema. Reinstala Faro de Cloudata desde una cuenta administradora.");
        var acl = new DirectorySecurity(); acl.SetAccessRuleProtection(true,false);
        foreach(var sid in new[]{WellKnownSidType.LocalSystemSid,WellKnownSidType.BuiltinAdministratorsSid})
            acl.AddAccessRule(new FileSystemAccessRule(new SecurityIdentifier(sid,null),FileSystemRights.FullControl,InheritanceFlags.ContainerInherit|InheritanceFlags.ObjectInherit,PropagationFlags.None,AccessControlType.Allow));
        directory.SetAccessControl(acl);
    }
    public static void Delete() { if(!Directory.Exists(Folder))return;PrepareDirectory();if(File.Exists(PathName)) File.Delete(PathName); }
    [StructLayout(LayoutKind.Sequential)] private struct Blob { public int Length; public IntPtr Data; }
    [DllImport("crypt32.dll",SetLastError=true,CharSet=CharSet.Unicode)] private static extern bool CryptProtectData(ref Blob data,string? description,IntPtr entropy,IntPtr reserved,IntPtr prompt,int flags,out Blob output);
    [DllImport("crypt32.dll",SetLastError=true,CharSet=CharSet.Unicode)] private static extern bool CryptUnprotectData(ref Blob data,IntPtr description,IntPtr entropy,IntPtr reserved,IntPtr prompt,int flags,out Blob output);
    [DllImport("kernel32.dll")] private static extern IntPtr LocalFree(IntPtr ptr);
    private static byte[] Transform(byte[] bytes,bool protect)
    {
        var b=new Blob{Length=bytes.Length,Data=Marshal.AllocHGlobal(bytes.Length)}; Marshal.Copy(bytes,0,b.Data,bytes.Length);
        try
        {
            Blob result; var ok=protect?CryptProtectData(ref b,"Niduvia device credentials",IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,5,out result):CryptUnprotectData(ref b,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,IntPtr.Zero,1,out result);
            if(!ok) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
            try {var output=new byte[result.Length]; Marshal.Copy(result.Data,output,0,output.Length);return output;} finally {LocalFree(result.Data);}
        } finally {Marshal.FreeHGlobal(b.Data);}
    }
    private static byte[] Protect(byte[] bytes)=>Transform(bytes,true);
    private static byte[] Unprotect(byte[] bytes)=>Transform(bytes,false);
}
