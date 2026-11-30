using System.Globalization;
using System.Text.Json;

namespace Niduvia.Core;

public sealed class Policy
{
    public int Version { get; set; }
    public string Timezone { get; set; } = "America/Lima";
    public int DailyLimitMinutes { get; set; } = 120;
    public string BedtimeStart { get; set; } = "21:00";
    public string BedtimeEnd { get; set; } = "07:00";
    public List<string> BlockedApps { get; set; } = [];
    public Dictionary<string,int> AppLimits { get; set; } = new(StringComparer.OrdinalIgnoreCase);
    public List<string> BlockedDomains { get; set; } = [];
    public List<string> EffectiveBlockedDomains { get; set; } = [];
    public List<string> AllowedDomains { get; set; } = [];
    public List<string> BlockedCategories { get; set; } = [];
    public bool SafeSearch { get; set; } = true;
    public bool Paused { get; set; }
    public bool LocationEnabled { get; set; }
}

public static class JsonDefaults
{
    public static readonly JsonSerializerOptions Options = new(JsonSerializerDefaults.Web) { PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower, DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull, WriteIndented = false };
}

public readonly record struct Decision(bool Block, string Reason);
public readonly record struct UsageSlice(string Day,int Seconds,DateTimeOffset End);

public static class PolicyEngine
{
    public static int EffectiveUsage(int local,int server,int pending) => Math.Max(local,checked(server+pending));
    public static TimeZoneInfo Zone(Policy policy)
    {
        try { return TimeZoneInfo.FindSystemTimeZoneById(policy.Timezone); }
        catch (TimeZoneNotFoundException) { return TimeZoneInfo.Utc; }
        catch (InvalidTimeZoneException) { return TimeZoneInfo.Utc; }
    }
    public static string Day(Policy policy, DateTimeOffset now) => TimeZoneInfo.ConvertTime(now, Zone(policy)).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
    public static IReadOnlyList<UsageSlice> SplitUsage(Policy policy,DateTimeOffset end,int seconds)
    {
        if(seconds is <0 or >300)throw new ArgumentOutOfRangeException(nameof(seconds));
        var slices=new List<UsageSlice>();var final=end.ToUnixTimeSeconds();
        if(seconds==0)return slices;
        var firstDay=Day(policy,DateTimeOffset.FromUnixTimeSeconds(final-seconds));
        var lastDay=Day(policy,DateTimeOffset.FromUnixTimeSeconds(final-1));
        if(firstDay==lastDay)return [new(firstDay,seconds,DateTimeOffset.FromUnixTimeSeconds(final))];
        string? day=null;var length=0;
        for(var second=final-seconds;second<final;second++)
        {
            var bucketDay=Day(policy,DateTimeOffset.FromUnixTimeSeconds(second));
            if(day!=null&&bucketDay!=day){slices.Add(new(day,length,DateTimeOffset.FromUnixTimeSeconds(second)));length=0;}
            day=bucketDay;length++;
        }
        if(day!=null)slices.Add(new(day,length,DateTimeOffset.FromUnixTimeSeconds(final)));
        return slices;
    }
    public static int UsageForDay(Policy policy,DateTimeOffset end,int seconds,string day)=>SplitUsage(policy,end,seconds).Where(s=>s.Day==day).Sum(s=>s.Seconds);
    public static string AppKey(string? path) {var value=(path??"").Replace('\\','/').Split('/').Last().ToLowerInvariant();return value.EndsWith(".exe")?value[..^4]:value;}
    public static bool IsBedtime(Policy p, DateTimeOffset now)
    {
        if (!TimeOnly.TryParseExact(p.BedtimeStart, "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var start) ||
            !TimeOnly.TryParseExact(p.BedtimeEnd, "HH:mm", CultureInfo.InvariantCulture, DateTimeStyles.None, out var end) || start == end) return false;
        var time = TimeOnly.FromDateTime(TimeZoneInfo.ConvertTime(now, Zone(p)).DateTime);
        return start < end ? time >= start && time < end : time >= start || time < end;
    }
    public static Decision Evaluate(Policy p, DateTimeOffset now, int dailySeconds, int bonusMinutes, string? app = null, int appSeconds = 0)
    {
        if (p.Paused) return new(true,"Tu familia ha pausado el dispositivo.");
        if (IsBedtime(p, now)) return new(true,"Es hora de descansar. Vuelve en tu horario permitido.");
        if (dailySeconds >= Math.Max(0, p.DailyLimitMinutes + bonusMinutes) * 60L) return new(true,"Completaste tu tiempo de hoy. Puedes solicitar más tiempo.");
        if (!string.IsNullOrWhiteSpace(app))
        {
            var key = AppKey(app);
            if (p.BlockedApps.Any(a => AppKey(a) == key)) return new(true,"Esta aplicación está restringida por tu familia.");
            var limit = p.AppLimits.FirstOrDefault(a => AppKey(a.Key) == key);
            if (limit.Key is not null && appSeconds >= Math.Max(0,limit.Value) * 60L) return new(true,"Completaste el tiempo de esta aplicación.");
        }
        return new(false,"");
    }
    public static string? Domain(string input)
    {
        input = input.Trim().ToLowerInvariant().TrimEnd('.');
        if (input.StartsWith("*.")) input = input[2..];
        if (input.Contains("://") && Uri.TryCreate(input,UriKind.Absolute,out var uri)) input = uri.Host;
        if (input.Length is < 3 or > 253 || input.Contains('/') || input.Contains(':') || input.Contains(' ') || !input.Contains('.')) return null;
        try { input = new IdnMapping().GetAscii(input); } catch { return null; }
        return input.Split('.').All(l => l.Length is > 0 and <= 63 && l.All(c => char.IsAsciiLetterOrDigit(c) || c == '-') && l[0]!='-' && l[^1]!='-') ? input : null;
    }
    public static bool Allowed(string domain, IEnumerable<string> allow) => allow.Select(Domain).Where(d=>d!=null).Any(d => domain == d || domain.EndsWith("."+d,StringComparison.Ordinal));
    public static IReadOnlySet<string> Domains(Policy p)
    {
        var domains = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var fallback=p.Version==0?p.BlockedCategories.SelectMany(CategoryDomains):[];
        foreach (var entry in p.EffectiveBlockedDomains.Concat(p.BlockedDomains).Concat(fallback))
        {
            var domain=Domain(entry); if (domain is null || Allowed(domain,p.AllowedDomains)) continue;
            domains.Add(domain); if (!domain.StartsWith("www.") && !Allowed("www."+domain,p.AllowedDomains)) domains.Add("www."+domain);
        }
        return domains;
    }
    public static IEnumerable<string> CategoryDomains(string category) => category switch
    {
        "adult" => ["pornhub.com","xvideos.com","xnxx.com","xhamster.com","redtube.com"],
        "gambling" => ["bet365.com","betfair.com","pokerstars.com","betano.com","stake.com"],
        "social" or "social_media" => ["facebook.com","instagram.com","tiktok.com","x.com","twitter.com","reddit.com"],
        "gaming" => ["roblox.com","epicgames.com","store.steampowered.com"],
        "video" or "streaming" => ["youtube.com","twitch.tv","netflix.com"],
        "proxy" or "proxies" => ["proxysite.com","croxyproxy.com","hide.me"],
        _ => []
    };
}
