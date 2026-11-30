using System.Text;

namespace Niduvia.Core;

/// <summary>Edits only complete, explicitly owned blocks and preserves unrelated bytes.</summary>
public static class HostsDocument
{
    public const string Begin="# BEGIN NIDUVIA MANAGED RULES";
    public const string End="# END NIDUVIA MANAGED RULES";
    public static string WithoutOwnedBlocks(string input)
    {
        var output=new StringBuilder();var owned=false;
        foreach(var line in Lines(input))
        {
            var marker=line.TrimEnd('\r','\n');
            if(marker==Begin){if(owned)throw new InvalidDataException("Bloque NIDUVIA anidado; no se modificó hosts.");owned=true;continue;}
            if(marker==End){if(!owned)throw new InvalidDataException("Marcador NIDUVIA sin inicio; no se modificó hosts.");owned=false;continue;}
            if(!owned)output.Append(line);
        }
        if(owned)throw new InvalidDataException("Bloque NIDUVIA incompleto; no se modificó hosts.");
        return output.ToString();
    }
    public static byte[] Replace(byte[] original,IEnumerable<string> rules,bool enabled)
    {
        if(original.Length>=2&&((original[0]==0xff&&original[1]==0xfe)||(original[0]==0xfe&&original[1]==0xff)))
            throw new InvalidDataException("El formato UTF-16 de hosts no está soportado; no se modificó el archivo.");
        // Latin-1 is a reversible byte mapping; comments in UTF-8/ANSI retain their bytes.
        var source=Encoding.Latin1.GetString(original);var clean=WithoutOwnedBlocks(source);
        if(!enabled)return Encoding.Latin1.GetBytes(clean);
        var newline=source.Contains("\r\n",StringComparison.Ordinal)?"\r\n":"\n";
        var output=new StringBuilder(clean);
        if(output.Length>0&&output[^1]!='\n')output.Append(newline);
        output.Append(Begin).Append(newline);
        foreach(var rule in rules)
        {
            if(rule.Any(c=>c>127||c=='\r'||c=='\n'))throw new InvalidDataException("Regla de hosts no válida.");
            output.Append(rule).Append(newline);
        }
        output.Append(End).Append(newline);return Encoding.Latin1.GetBytes(output.ToString());
    }
    public static Dictionary<string,string> Entries(string input)
    {
        var result=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
        foreach(var raw in Lines(input))
        {
            var line=raw.Split('#')[0];var values=line.Split((char[]?)null,StringSplitOptions.RemoveEmptyEntries);
            if(values.Length<2)continue;
            foreach(var name in values.Skip(1))result.TryAdd(name,values[0]);
        }
        return result;
    }
    private static IEnumerable<string> Lines(string text)
    {
        var start=0;
        for(var i=0;i<text.Length;i++)if(text[i]=='\n'){yield return text[start..(i+1)];start=i+1;}
        if(start<text.Length)yield return text[start..];
    }
}
