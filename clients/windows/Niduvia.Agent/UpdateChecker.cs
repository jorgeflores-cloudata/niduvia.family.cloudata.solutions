using System.Net.Http.Headers;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Niduvia.Agent;

internal sealed record AvailableUpdate(Version Version,bool IsPrerelease)
{
    internal string AssetName=>$"Niduvia-Setup-{Version}-win-x64.exe";
    internal Uri DownloadUri=>new($"https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/v{Version}/{AssetName}");
}

internal static partial class UpdateChecker
{
    internal const string ReleasesEndpoint="https://api.github.com/repos/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases?per_page=15";
    private const int MaximumResponseBytes=2*1024*1024;
    private static readonly HttpClient Client=new(new HttpClientHandler{AllowAutoRedirect=false}){Timeout=TimeSpan.FromSeconds(12)};

    internal static Task<AvailableUpdate?> CheckAsync(string currentVersion,CancellationToken cancellationToken)=>
        CheckAsync(Client,Version.Parse(currentVersion),cancellationToken);

    internal static async Task<AvailableUpdate?> CheckAsync(HttpClient client,Version currentVersion,CancellationToken cancellationToken)
    {
        using var deadline=CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(TimeSpan.FromSeconds(12));
        cancellationToken=deadline.Token;
        using var request=new HttpRequestMessage(HttpMethod.Get,ReleasesEndpoint);
        request.Headers.UserAgent.Add(new ProductInfoHeaderValue("Niduvia",currentVersion.ToString()));
        request.Headers.Accept.Add(new MediaTypeWithQualityHeaderValue("application/vnd.github+json"));
        using var response=await client.SendAsync(request,HttpCompletionOption.ResponseHeadersRead,cancellationToken);
        response.EnsureSuccessStatusCode();
        if(response.Content.Headers.ContentLength>MaximumResponseBytes)throw new InvalidDataException("Respuesta de actualizaciones demasiado grande.");
        await using var source=await response.Content.ReadAsStreamAsync(cancellationToken);
        using var buffer=new MemoryStream();
        var chunk=new byte[8192];int read;
        while((read=await source.ReadAsync(chunk,cancellationToken))>0)
        {
            if(buffer.Length+read>MaximumResponseBytes)throw new InvalidDataException("Respuesta de actualizaciones demasiado grande.");
            buffer.Write(chunk,0,read);
        }
        using var json=JsonDocument.Parse(buffer.ToArray(),new JsonDocumentOptions{MaxDepth=24});
        return SelectLatest(json.RootElement,currentVersion);
    }

    internal static AvailableUpdate? SelectLatest(JsonElement releases,Version currentVersion)
    {
        if(releases.ValueKind!=JsonValueKind.Array)throw new JsonException("La respuesta de actualizaciones no es una lista.");
        AvailableUpdate? latest=null;
        foreach(var release in releases.EnumerateArray())
        {
            if(release.ValueKind!=JsonValueKind.Object||!release.TryGetProperty("draft",out var draft)||draft.ValueKind!=JsonValueKind.False||
                !release.TryGetProperty("published_at",out var published)||published.ValueKind!=JsonValueKind.String||!DateTimeOffset.TryParse(published.GetString(),out _)||
                !release.TryGetProperty("tag_name",out var tag)||tag.ValueKind!=JsonValueKind.String)continue;
            var match=ReleaseTag().Match(tag.GetString()!);
            if(!match.Success||!Version.TryParse(match.Groups[1].Value,out var version)||version<=currentVersion||
                (latest!=null&&version<=latest.Version))continue;
            var expected=$"Niduvia-Setup-{version}-win-x64.exe";
            if(!release.TryGetProperty("assets",out var assets)||assets.ValueKind!=JsonValueKind.Array||
                !assets.EnumerateArray().Any(asset=>asset.ValueKind==JsonValueKind.Object&&
                    asset.TryGetProperty("name",out var name)&&name.ValueKind==JsonValueKind.String&&name.GetString()==expected&&
                    asset.TryGetProperty("state",out var state)&&state.ValueKind==JsonValueKind.String&&state.GetString()=="uploaded"))continue;
            latest=new(version,release.TryGetProperty("prerelease",out var prerelease)&&prerelease.ValueKind==JsonValueKind.True);
        }
        return latest;
    }

    [GeneratedRegex(@"\Av((?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*))\z",RegexOptions.CultureInvariant)]
    private static partial Regex ReleaseTag();
}
