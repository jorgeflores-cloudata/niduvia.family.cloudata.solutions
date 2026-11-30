using System.IO.Pipes;
using System.Text;
using System.Text.Json;
using Niduvia.Core;

namespace Niduvia.Agent;

internal static class PipeClient
{
    public const string PipeName="Cloudata.Niduvia.v1";
    public static async Task<JsonElement> Send(object request)
    {
        using var timeout=new CancellationTokenSource(TimeSpan.FromSeconds(12));
        await using var pipe=new NamedPipeClientStream(".",PipeName,PipeDirection.InOut,PipeOptions.Asynchronous,System.Security.Principal.TokenImpersonationLevel.Impersonation);
        await pipe.ConnectAsync(timeout.Token);
        // Reject a pipe planted by an interactive user before sending a pairing code.
        if(!Native.GetNamedPipeServerProcessId(pipe.SafePipeHandle.DangerousGetHandle(),out var serverPid))throw new UnauthorizedAccessException("No se pudo verificar el servicio de Faro de Cloudata.");
        using(var server=System.Diagnostics.Process.GetProcessById((int)serverPid))
            if(server.SessionId!=0||!string.Equals(server.ProcessName,"Niduvia",StringComparison.OrdinalIgnoreCase))throw new UnauthorizedAccessException("El servicio de protección no es auténtico.");
        await using var writer=new StreamWriter(pipe,new UTF8Encoding(false),4096,true){AutoFlush=true};
        using var reader=new StreamReader(pipe,Encoding.UTF8,false,4096,true);
        await writer.WriteLineAsync(JsonSerializer.Serialize(request,JsonDefaults.Options).AsMemory(),timeout.Token);
        var line=await reader.ReadLineAsync(timeout.Token)??throw new IOException("El servicio no respondió.");
        var response=JsonSerializer.Deserialize<JsonElement>(line,JsonDefaults.Options);
        if(response.TryGetProperty("error",out var error))throw new InvalidOperationException(error.GetString());
        return response;
    }
}
