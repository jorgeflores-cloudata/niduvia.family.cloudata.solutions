using Niduvia.Core;
using System.Net;
using System.Text;

namespace Niduvia.Agent;

internal static class HostsFilter
{
    private const string Begin="# BEGIN NIDUVIA MANAGED RULES";
    private const string End="# END NIDUVIA MANAGED RULES";
    private static string HostsPath=>Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System),@"drivers\etc\hosts");
    public static (bool Active,string Warning) Apply(Policy policy,bool enabled,string apiBase)
    {
        var current=File.ReadAllText(HostsPath);var clean=RemoveBlock(current);
        var block=new StringBuilder();
        var safeSearchSuccess=true;
        if(enabled)
        {
            var apiHost=new Uri(apiBase).Host;
            block.AppendLine(Begin);
            foreach(var domain in PolicyEngine.Domains(policy).Where(d=>d!=apiHost&&!apiHost.EndsWith("."+d,StringComparison.OrdinalIgnoreCase)).Order()) block.Append("0.0.0.0 ").AppendLine(domain);
            if(policy.SafeSearch)
            {
                safeSearchSuccess &= AddSafeSearch(block,"forcesafesearch.google.com",["www.google.com","google.com","www.google.com.pe","google.com.pe"]);
                safeSearchSuccess &= AddSafeSearch(block,"strict.bing.com",["www.bing.com","bing.com"]);
                safeSearchSuccess &= AddSafeSearch(block,"restrict.youtube.com",["www.youtube.com","m.youtube.com","youtubei.googleapis.com","youtube.googleapis.com"]);
            }
            block.AppendLine(End);
        }
        var final=clean.TrimEnd()+Environment.NewLine+(enabled?block.ToString():"");
        if(current!=final) File.WriteAllText(HostsPath,final,new UTF8Encoding(false));
        return (enabled&&safeSearchSuccess,safeSearchSuccess?"":"Se aplicaron los dominios restringidos, pero no se pudo resolver SafeSearch. Revisa la conexión DNS y vuelve a aplicar las reglas.");
    }
    private static bool AddSafeSearch(StringBuilder block,string target,string[] aliases)
    {
        try
        {
            var task=Dns.GetHostAddressesAsync(target);
            if(!task.Wait(TimeSpan.FromSeconds(3)))return false;
            var ip=task.Result.FirstOrDefault(a=>a.AddressFamily==System.Net.Sockets.AddressFamily.InterNetwork&&!IPAddress.IsLoopback(a)&&!a.Equals(IPAddress.Any));
            if(ip==null)return false;
            block.Append(ip).Append(' ').AppendLine(string.Join(' ',aliases));return true;
        }catch{return false;}
    }
    public static string RemoveBlock(string input)
    {
        var a=input.IndexOf(Begin,StringComparison.Ordinal);if(a<0)return input;
        var b=input.IndexOf(End,a,StringComparison.Ordinal);if(b<0)throw new InvalidDataException("Bloque NIDUVIA incompleto en hosts; no se modificó el archivo.");
        return input.Remove(a,b+End.Length-a);
    }
    public static void Clear(){var text=File.ReadAllText(HostsPath);var clean=RemoveBlock(text);if(clean!=text)File.WriteAllText(HostsPath,clean,new UTF8Encoding(false));}
}
