using System.Text.RegularExpressions;

namespace Myano.Jsqlite.Sql;

public static class SqlText
{
    public static string Snippet(string? sql)
    {
        if (sql == null)
        {
            return "";
        }

        var collapsed = Regex.Replace(sql.Trim(), "\\s+", " ");
        return collapsed.Length <= 160 ? collapsed : collapsed[..160] + "...";
    }
}
