using System.Net;
using System.Text.Json;
using Niduvia.Agent;

internal static class UpdateCheckerTests
{
    internal static async Task Run(Action<bool,string> check)
    {
        object Release(string tag,string asset,bool prerelease=false,bool draft=false,string? published="2026-11-30T12:00:00Z",string state="uploaded")=>
            new{tag_name=tag,draft,published_at=published,prerelease,assets=new[]{new{name=asset,state,browser_download_url="https://untrusted.invalid/other.exe"}}};
        var entries=new[]
        {
            Release("v1.0.9","Faro-Setup-1.0.9-win-x64.exe"),
            Release("v1.0.10","Faro-Setup-1.0.10-win-x64.exe",prerelease:true),
            Release("v9.0.0","Faro-Setup-9.0.0-win-x64.exe",draft:true),
            Release("v8.0.0","Faro-Setup-8.0.0-win-x64.exe",published:null),
            Release("v7.0.0","Faro-Setup-7.0.1-win-x64.exe"),
            Release("v6.0.0","Faro-Setup-6.0.0-win-x64.exe",state:"new"),
            Release("v5.0.0-beta","Faro-Setup-5.0.0-win-x64.exe"),
            Release("v04.0.0","Faro-Setup-4.0.0-win-x64.exe"),
            Release("v999999999999.0.0","Faro-Setup-999999999999.0.0-win-x64.exe"),
            Release("v1.0.11","Niduvia-Setup-1.0.11-win-x64.exe")
        };
        var json=JsonSerializer.SerializeToElement(entries);
        var latest=UpdateChecker.SelectLatest(json,new Version(1,0,4));
        check(latest?.Version==new Version(1,0,10)&&latest.IsPrerelease,"Manual updates compare numeric versions and include published prereleases, ignoring drafts, malformed tags and missing assets");
        check(latest?.DownloadUri.AbsoluteUri=="https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases/download/v1.0.10/Faro-Setup-1.0.10-win-x64.exe","Update download URL uses the Faro filename on the fixed official repository, never the API-supplied URL");
        var legacyOnly=JsonSerializer.SerializeToElement(new[]{Release("v1.0.11","Niduvia-Setup-1.0.11-win-x64.exe")});
        check(UpdateChecker.SelectLatest(legacyOnly,new Version(1,0,4))==null,"Future updates require the canonical Faro asset rather than a legacy installer alias");
        var transition=JsonSerializer.SerializeToElement(new[]{Release("v1.0.4","Faro-Setup-1.0.4-win-x64.exe"),Release("v1.0.3","Niduvia-Setup-1.0.3-win-x64.exe")});
        check(UpdateChecker.SelectLatest(transition,new Version(1,0,2))?.AssetName=="Faro-Setup-1.0.4-win-x64.exe","The Faro checker selects the branded installer when release history contains legacy names");
        check(UpdateChecker.SelectLatest(json,new Version(1,0,10))==null,"Manual updates never offer the current version or a downgrade");
        var empty=JsonSerializer.SerializeToElement(Array.Empty<object>());
        check(UpdateChecker.SelectLatest(empty,new Version(1,0,4))==null,"An empty published release list reports no available update");
        var malformed=false;try{UpdateChecker.SelectLatest(JsonSerializer.SerializeToElement(new{}),new Version(1,0,4));}catch(JsonException){malformed=true;}
        check(malformed,"An invalid update response is an error, not a false up-to-date result");
        var requests=0;
        using(var client=new HttpClient(new FakeHandler(request=>
        {
            requests++;
            check(request.Method==HttpMethod.Get&&request.RequestUri?.AbsoluteUri==UpdateChecker.ReleasesEndpoint,"Manual updates use only the fixed GitHub release channel");
            check(request.Headers.Authorization==null&&request.Headers.UserAgent.Single().Product?.Name=="Faro","Public update checks identify Faro and send no device credentials");
            return new(HttpStatusCode.OK){Content=new StringContent(json.GetRawText())};
        })))
        {
            var fetched=await UpdateChecker.CheckAsync(client,new Version(1,0,4),CancellationToken.None);
            check(fetched?.Version==new Version(1,0,10)&&requests==1,"Checking releases never downloads or runs an installer automatically");
        }
        using(var client=new HttpClient(new FakeHandler(_=>new(HttpStatusCode.TooManyRequests))))
        {
            var rejected=false;try{await UpdateChecker.CheckAsync(client,new Version(1,0,4),CancellationToken.None);}catch(HttpRequestException){rejected=true;}
            check(rejected,"GitHub rate limits are reported as retryable update errors");
        }
        using(var client=new HttpClient(new FakeHandler(_=>new(HttpStatusCode.OK){Content=new ByteArrayContent(new byte[2*1024*1024+1])})))
        {
            var oversized=false;try{await UpdateChecker.CheckAsync(client,new Version(1,0,4),CancellationToken.None);}catch(InvalidDataException){oversized=true;}
            check(oversized,"Manual update responses have a bounded size");
        }
        using(var cancel=new CancellationTokenSource())
        using(var client=new HttpClient(new FakeHandler(_=>new(HttpStatusCode.OK){Content=new StringContent("[]")})))
        {
            cancel.Cancel();var cancelled=false;
            try{await UpdateChecker.CheckAsync(client,new Version(1,0,4),cancel.Token);}catch(OperationCanceledException){cancelled=true;}
            check(cancelled,"Closing the configuration window can cancel an update check");
        }
    }

    private sealed class FakeHandler(Func<HttpRequestMessage,HttpResponseMessage> action):HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken cancellationToken)
        {
            cancellationToken.ThrowIfCancellationRequested();
            return Task.FromResult(action(request));
        }
    }
}
