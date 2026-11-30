using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Security.Principal;
using System.Text;
using Microsoft.Win32.SafeHandles;

namespace Niduvia.Agent;

internal record UserSession(int Id,string Sid,string Name,bool Active);
internal record UserAccount(string Name,string Sid,bool? IsAdministrator)
{
    public override string ToString()=>Name+(IsAdministrator switch{true=>" — Administrador",false=>" — Estándar",_=>" — Tipo de cuenta sin identificar"});
}
internal static class Native
{
    [DllImport("kernel32.dll",SetLastError=true)] private static extern SafeProcessHandle OpenProcess(uint access,bool inherit,int processId);
    [DllImport("advapi32.dll",SetLastError=true)] private static extern bool OpenProcessToken(SafeProcessHandle process,uint access,out SafeAccessTokenHandle token);
    [StructLayout(LayoutKind.Sequential)] private struct WtsSession { public int Id; public IntPtr Station; public int State; }
    [StructLayout(LayoutKind.Sequential,CharSet=CharSet.Unicode)] private struct StartupInfo { public int cb; public string? reserved,desktop,title; public int x,y,xsize,ysize,xchars,ychars,fill,flags; public short show,reserved2; public IntPtr reservedPtr,stdin,stdout,stderr; }
    [StructLayout(LayoutKind.Sequential)] private struct ProcessInfo { public IntPtr Process,Thread; public uint ProcessId,ThreadId; }
    [StructLayout(LayoutKind.Sequential)] private struct LastInput { public uint Size,Time; }
    [DllImport("wtsapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)] private static extern bool WTSEnumerateSessions(IntPtr server,int reserved,int version,out IntPtr sessions,out int count);
    [DllImport("wtsapi32.dll",CharSet=CharSet.Unicode)] private static extern bool WTSQuerySessionInformation(IntPtr server,int session,int info,out IntPtr data,out int bytes);
    [DllImport("wtsapi32.dll")] private static extern void WTSFreeMemory(IntPtr p);
    [DllImport("wtsapi32.dll",SetLastError=true)] private static extern bool WTSQueryUserToken(uint session,out IntPtr token);
    [DllImport("userenv.dll",SetLastError=true)] private static extern bool CreateEnvironmentBlock(out IntPtr env,IntPtr token,bool inherit);
    [DllImport("userenv.dll")] private static extern bool DestroyEnvironmentBlock(IntPtr env);
    [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)] private static extern bool CreateProcessAsUser(IntPtr token,string? app,StringBuilder command,IntPtr procAttrs,IntPtr threadAttrs,bool inherit,uint flags,IntPtr environment,string? currentDirectory,ref StartupInfo startup,out ProcessInfo process);
    [DllImport("kernel32.dll")] private static extern bool CloseHandle(IntPtr handle);
    [DllImport("user32.dll")] public static extern bool LockWorkStation();
    [DllImport("user32.dll")] private static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] private static extern uint GetWindowThreadProcessId(IntPtr hwnd,out uint pid);
    [DllImport("user32.dll")] private static extern bool GetLastInputInfo(ref LastInput input);
    [DllImport("kernel32.dll")] public static extern bool GetNamedPipeClientProcessId(IntPtr pipe,out uint pid);
    [DllImport("kernel32.dll")] public static extern bool GetNamedPipeServerProcessId(IntPtr pipe,out uint pid);
    [DllImport("netapi32.dll",CharSet=CharSet.Unicode)] private static extern int NetUserGetLocalGroups(string? server,string user,int level,int flags,out IntPtr buffer,int maximum,out int read,out int total);
    [DllImport("netapi32.dll")] private static extern int NetApiBufferFree(IntPtr buffer);
    public static List<UserSession> Sessions()
    {
        var results=new List<UserSession>();
        if(!WTSEnumerateSessions(IntPtr.Zero,0,1,out var pointer,out var count)) throw new System.ComponentModel.Win32Exception(Marshal.GetLastWin32Error());
        try
        {
            for(var i=0;i<count;i++)
            {
                var data=Marshal.PtrToStructure<WtsSession>(pointer+i*Marshal.SizeOf<WtsSession>());
                var name=SessionValue(data.Id,5);var domain=SessionValue(data.Id,7);
                if(string.IsNullOrWhiteSpace(name)) continue;
                try { var account=new NTAccount(string.IsNullOrEmpty(domain)?name:domain+"\\"+name); var sid=(SecurityIdentifier)account.Translate(typeof(SecurityIdentifier)); results.Add(new(data.Id,sid.Value,account.Value,data.State==0)); }
                catch(IdentityNotMappedException) {results.Add(new(data.Id,"",name,data.State==0));}
            }
        } finally {WTSFreeMemory(pointer);}
        return results;
    }
    private static string SessionValue(int session,int info)
    {
        if(!WTSQuerySessionInformation(IntPtr.Zero,session,info,out var ptr,out _))return "";
        try{return Marshal.PtrToStringUni(ptr)??"";}finally{WTSFreeMemory(ptr);}
    }
    public static bool LaunchCompanion(int session)
    {
        if(!WTSQueryUserToken((uint)session,out var token))return false;
        var env=IntPtr.Zero;
        try
        {
            if(!CreateEnvironmentBlock(out env,token,false))return false;
            var startup=new StartupInfo{cb=Marshal.SizeOf<StartupInfo>(),desktop="winsta0\\default"};
            var exe=Environment.ProcessPath!;
            if(!CreateProcessAsUser(token,exe,new StringBuilder('"'+exe+'"'+" --session"),IntPtr.Zero,IntPtr.Zero,false,0x400,env,Path.GetDirectoryName(exe),ref startup,out var pi))return false;
            CloseHandle(pi.Process);CloseHandle(pi.Thread);return true;
        }finally{if(env!=IntPtr.Zero)DestroyEnvironmentBlock(env);CloseHandle(token);}
    }
    public static (string App,int IdleSeconds) Foreground()
    {
        var input=new LastInput{Size=(uint)Marshal.SizeOf<LastInput>()};GetLastInputInfo(ref input);
        var idle=(int)((unchecked((uint)Environment.TickCount)-input.Time)/1000);
        GetWindowThreadProcessId(GetForegroundWindow(),out var pid);
        try{using var process=Process.GetProcessById((int)pid);return(process.ProcessName+".exe",idle);}catch{return("",idle);}
    }
    public static bool IsAdministrator()=>new WindowsPrincipal(WindowsIdentity.GetCurrent()).IsInRole(WindowsBuiltInRole.Administrator);
    public static string CurrentSid()=>WindowsIdentity.GetCurrent().User?.Value??"";
    internal static string? ProcessOwnerSid(int processId)
    {
        try
        {
            using var process=OpenProcess(0x1000,false,processId); // PROCESS_QUERY_LIMITED_INFORMATION
            if(process.IsInvalid)return null;
            if(!OpenProcessToken(process,0x0008,out var token)){token?.Dispose();return null;} // TOKEN_QUERY
            using(token)
            using(var identity=new WindowsIdentity(token.DangerousGetHandle()))return identity.User?.Value;
        }
        catch(System.ComponentModel.Win32Exception){return null;}
        catch(ArgumentException){return null;}
    }
    public static bool? IsAdministratorAccount(string sid)
    {
        IntPtr buffer=IntPtr.Zero;
        try
        {
            var name=((NTAccount)new SecurityIdentifier(sid).Translate(typeof(NTAccount))).Value;
            var admin=((NTAccount)new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid,null).Translate(typeof(NTAccount))).Value.Split('\\').Last();
            var status=NetUserGetLocalGroups(null,name,0,1,out buffer,-1,out var read,out _);
            if(status!=0)return null;
            for(var i=0;i<read;i++)if(string.Equals(Marshal.PtrToStringUni(Marshal.ReadIntPtr(buffer,i*IntPtr.Size)),admin,StringComparison.OrdinalIgnoreCase))return true;
            return false;
        }
        catch{return null;}
        finally{if(buffer!=IntPtr.Zero)NetApiBufferFree(buffer);}
    }
    public static List<UserAccount> LocalUsers()
    {
        var result=new List<UserAccount>();
        // Local user profiles are already SID-keyed by Windows; no shell or directory dependency is needed.
        using var key=Microsoft.Win32.Registry.LocalMachine.OpenSubKey(@"SOFTWARE\Microsoft\Windows NT\CurrentVersion\ProfileList");
        if(key!=null)foreach(var sid in key.GetSubKeyNames().Where(k=>k.StartsWith("S-1-",StringComparison.Ordinal)))
            try{var identity=new SecurityIdentifier(sid);if(identity.IsAccountSid())result.Add(new(((NTAccount)identity.Translate(typeof(NTAccount))).Value,sid,IsAdministratorAccount(sid)));}catch{}
        try{foreach(var session in Sessions())if(session.Sid!=""&&!result.Any(u=>u.Sid==session.Sid))result.Add(new(session.Name,session.Sid,IsAdministratorAccount(session.Sid)));}catch(System.ComponentModel.Win32Exception){/* Keep the profiles that Windows already exposed. */}
        return result.OrderBy(u=>u.Name).ToList();
    }
}
