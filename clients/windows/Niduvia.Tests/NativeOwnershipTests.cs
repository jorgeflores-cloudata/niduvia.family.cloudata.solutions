using Niduvia.Agent;

internal static class NativeOwnershipTests
{
    internal static void Run(Action<bool,string> check)
    {
        check(Native.ProcessOwnerSid(Environment.ProcessId)==Native.CurrentSid(),"A query-only process token reports the current process owner SID");
        check(Native.ProcessOwnerSid(-1)==null,"An unavailable process owner fails closed without closing any process");
    }
}
