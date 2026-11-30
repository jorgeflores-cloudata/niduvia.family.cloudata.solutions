using System.Diagnostics;
using System.ServiceProcess;

namespace Niduvia.Agent;

internal static class Program
{
    internal static string Version { get; } = typeof(Program).Assembly.GetName().Version!.ToString(3);

    [STAThread]
    private static void Main(string[] args)
    {
        if(args.Contains("--service")){ServiceBase.Run(new ProtectionService());return;}
        if(args.Contains("--cleanup"))
        {
            if(!Native.IsAdministrator())return;
            CloseUserInterfaces();
            try{HostsFilter.Clear();ProtectedStore.Delete();}catch{}
            return;
        }
        if(args.Contains("--close-ui")){if(Native.IsAdministrator())CloseUserInterfaces();return;}
        ApplicationConfiguration.Initialize();
        if(args.Contains("--session"))
        {
            using var mutex=new Mutex(true,"Local\\Niduvia.Session."+Native.CurrentSid(),out var created);
            if(!created)return;
            Application.Run(new SessionContext());return;
        }
        if(!Native.IsAdministrator())
        {
            try{Process.Start(new ProcessStartInfo(Environment.ProcessPath!,"--configure"){UseShellExecute=true,Verb="runas"});}catch{}
            return;
        }
        Application.Run(new ManagementForm());
    }
    private static void CloseUserInterfaces()
    {
        foreach(var process in Process.GetProcessesByName("Niduvia"))using(process)
            try{if(process.Id!=Environment.ProcessId&&process.SessionId!=0&&string.Equals(process.MainModule?.FileName,Environment.ProcessPath,StringComparison.OrdinalIgnoreCase))process.Kill();}catch{}
    }
}
