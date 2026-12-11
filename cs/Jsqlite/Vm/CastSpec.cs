namespace Myano.Jsqlite.Vm;

/// <summary>常量池裡給 Cast 用的型別描述。</summary>
public sealed record CastSpec(string Type, int Length, int Scale);
