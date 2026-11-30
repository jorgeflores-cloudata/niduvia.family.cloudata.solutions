namespace Niduvia.Core;

/// <summary>Retries transient work failures; only the owning service token ends the loop.</summary>
public static class BackgroundLoop
{
    public static async Task Run(Func<CancellationToken,Task> work,TimeSpan interval,CancellationToken stop,Action<Exception> error)
    {
        while(!stop.IsCancellationRequested)
        {
            try { await work(stop); }
            catch(OperationCanceledException) when(stop.IsCancellationRequested) { break; }
            catch(Exception ex) { error(ex); }
            try { await Task.Delay(interval,stop); }
            catch(OperationCanceledException) when(stop.IsCancellationRequested) { break; }
        }
    }
}
