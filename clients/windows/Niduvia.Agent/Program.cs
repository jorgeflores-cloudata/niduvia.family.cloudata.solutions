using System.Diagnostics;
using System.ServiceProcess;

namespace Niduvia.Agent;

internal static class Program
{
    internal const string ProductName="Faro de Cloudata";
    internal const string Wordmark="FARO";
    internal static string Version { get; } = typeof(Program).Assembly.GetName().Version!.ToString(3);

    [STAThread]
    private static int Main(string[] args)
    {
        if(args.Contains("--service")){ServiceBase.Run(new ProtectionService());return 0;}
        if(args.Contains("--cleanup"))
        {
            if(!Native.IsAdministrator())return 5;
            return RunCleanup(()=>{if(CloseUserInterfaces()!=0)throw new IOException("No se pudieron cerrar todas las ventanas de Faro de Cloudata.");},HostsFilter.Clear,ProtectedStore.Delete,e=>Console.Error.WriteLine(e.Message));
        }
        if(args.Contains("--close-ui"))return Native.IsAdministrator()?CloseUserInterfaces():5;
        if(args.Contains("--diagnostics"))
        {
            try{var status=PipeClient.Send(new{action="status"}).GetAwaiter().GetResult();Console.WriteLine(status.GetRawText());return 0;}
            catch(Exception error){Console.Error.WriteLine(error.Message);return 1;}
        }
        ApplicationConfiguration.Initialize();
        if(args.Contains("--session"))
        {
            using var mutex=new Mutex(true,"Local\\Niduvia.Session."+Native.CurrentSid(),out var created);
            if(!created)return 0;
            Application.Run(new SessionContext());return 0;
        }
        if(!Native.IsAdministrator())
        {
            try{Process.Start(new ProcessStartInfo(Environment.ProcessPath!,"--configure"){UseShellExecute=true,Verb="runas"});}catch{}
            return 0;
        }
        Application.Run(new ManagementForm());
        return 0;
    }
    internal static int RunCleanup(Action close,Action clearHosts,Action clearState,Action<Exception> report)
    {
        var failed=false;
        foreach(var step in new[]{close,clearHosts,clearState})try{step();}catch(Exception error){failed=true;report(error);}
        return failed?1:0;
    }
    private static int CloseUserInterfaces()
    {
        var result=0;
        foreach(var process in Process.GetProcessesByName("Niduvia"))using(process)
            try
            {
                if(process.Id!=Environment.ProcessId&&process.SessionId!=0&&string.Equals(process.MainModule?.FileName,Environment.ProcessPath,StringComparison.OrdinalIgnoreCase))
                {process.Kill();if(!process.WaitForExit(5000))result=1;}
            }
            catch(InvalidOperationException){/* Already exited. */}
            catch{result=1;}
        return result;
    }
}
