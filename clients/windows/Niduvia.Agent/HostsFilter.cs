using Niduvia.Core;
using System.Net;
using System.Text;

namespace Niduvia.Agent;

internal static class HostsFilter
{
    private static readonly object writeGate=new();
    private static string HostsPath=>Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System),@"drivers\etc\hosts");
    public static (bool Active,string Warning) Apply(Policy policy,bool enabled,string apiBase,CancellationToken token=default)
        =>ApplyToFile(HostsPath,policy,enabled,apiBase,Resolve,token);
    internal static (bool Active,string Warning) ApplyToFile(string path,Policy policy,bool enabled,string apiBase,Func<string,IPAddress?> resolver,CancellationToken token=default)
    {
        lock(writeGate)
        {
            token.ThrowIfCancellationRequested();var original=File.ReadAllBytes(path);
            var text=Encoding.Latin1.GetString(original);var clean=HostsDocument.WithoutOwnedBlocks(text);
            var foreign=HostsDocument.Entries(clean);var existing=HostsDocument.Entries(text);
            var rules=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);var warnings=new List<string>();
            if(enabled)
            {
                var apiHost=new Uri(apiBase).Host;
                foreach(var domain in PolicyEngine.Domains(policy).Where(d=>d!=apiHost&&!apiHost.EndsWith("."+d,StringComparison.OrdinalIgnoreCase)).Order())rules[domain]="0.0.0.0";
                if(policy.SafeSearch)
                {
                    AddSafeSearch("forcesafesearch.google.com",["www.google.com","google.com","www.google.com.pe","google.com.pe"]);
                    AddSafeSearch("strict.bing.com",["www.bing.com","bing.com"]);
                    AddSafeSearch("restrict.youtube.com",["www.youtube.com","m.youtube.com","youtubei.googleapis.com","youtube.googleapis.com"]);
                }
                foreach(var conflict in rules.Keys.Where(k=>foreign.TryGetValue(k,out var address)&&address!=rules[k]).ToArray())
                {rules.Remove(conflict);warnings.Add("Hay una entrada previa de hosts que impide aplicar todas las reglas de Faro de Cloudata.");}
            }
            var next=HostsDocument.Replace(original,rules.OrderBy(x=>x.Key).Select(x=>x.Value+" "+x.Key),enabled);
            token.ThrowIfCancellationRequested();
            if(!original.AsSpan().SequenceEqual(next))AtomicWrite(path,next,token);
            return(enabled&&warnings.Count==0,string.Join(" ",warnings.Distinct()));

            void AddSafeSearch(string target,string[] aliases)
            {
                token.ThrowIfCancellationRequested();IPAddress? address=null;
                try{address=resolver(target);}catch{}
                token.ThrowIfCancellationRequested();
                if(address==null||IPAddress.IsLoopback(address)||address.Equals(IPAddress.Any))
                {
                    warnings.Add("No se pudo verificar SafeSearch por DNS; se reintentará automáticamente.");
                    foreach(var alias in aliases)if(!rules.ContainsKey(alias)&&existing.TryGetValue(alias,out var old)&&IPAddress.TryParse(old,out var parsed)&&!IPAddress.IsLoopback(parsed)&&!parsed.Equals(IPAddress.Any))rules[alias]=old;
                    return;
                }
                foreach(var alias in aliases)rules.TryAdd(alias,address.ToString());
            }
        }
    }
    private static IPAddress? Resolve(string target)
    {
        try
        {
            var task=Dns.GetHostAddressesAsync(target);
            return task.Wait(TimeSpan.FromSeconds(3))?task.Result.FirstOrDefault(a=>a.AddressFamily==System.Net.Sockets.AddressFamily.InterNetwork):null;
        }catch{return null;}
    }
    private static void AtomicWrite(string path,byte[] content,CancellationToken token)
    {
        var temporary=path+".niduvia-"+Guid.NewGuid().ToString("N")+".tmp";
        try{File.WriteAllBytes(temporary,content);token.ThrowIfCancellationRequested();File.Replace(temporary,path,null);}
        finally{if(File.Exists(temporary))File.Delete(temporary);}
    }
    public static string RemoveBlock(string input)=>HostsDocument.WithoutOwnedBlocks(input);
    public static void Clear()=>Apply(new(),false,"https://family.cloudata.solutions/niduvia/api");
}
