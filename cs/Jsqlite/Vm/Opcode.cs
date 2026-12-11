namespace Myano.Jsqlite.Vm;

/// <summary>
/// 操作碼名字對齊 SQLite 虛擬機，編號是聲明順序，不抄 sqlite 的數值。
/// 每條指令的操作數是 p1、p2、p3。
/// </summary>
public enum Opcode
{
    /// <summary>p1 = 游標號，p2 = 常量池裡的表名。</summary>
    OpenRead,
    /// <summary>p1 = 游標號，p2 = 常量池裡的表名。</summary>
    OpenWrite,
    /// <summary>p1 = 游標；表空則跳到 p2。</summary>
    Rewind,
    /// <summary>當前行的第 p2 列寫入寄存器 p3。</summary>
    Column,
    /// <summary>寄存器 p1 = p2。p2 是放得下 int 的有符號字面量。</summary>
    Integer,
    /// <summary>寄存器 p1 = 常量池 p2 裡的 long。</summary>
    Int64,
    /// <summary>寄存器 p1 = 常量池 p2 裡的字符串。</summary>
    String,
    /// <summary>寄存器 p1 = null。</summary>
    Null,
    /// <summary>比較 r[p1] 與 r[p3]；條件成立則跳到 p2。任一為 null 則不跳。</summary>
    Eq,
    Lt,
    Gt,
    /// <summary>跳到 p2。</summary>
    Goto,
    /// <summary>留給整數主鍵。目前不生成。</summary>
    Rowid,
    /// <summary>從寄存器 p1 起連續 p2 個值打成記錄，放到 r[p3]。</summary>
    MakeRecord,
    /// <summary>游標 p1 的表追加 r[p2] 這條記錄。</summary>
    Insert,
    /// <summary>從 r[p1] 起 p2 個寄存器作為一行輸出。</summary>
    ResultRow,
    /// <summary>游標 p1 前進；還有行則跳到 p2。</summary>
    Next,
    Halt,
    /// <summary>p1 = 游標，p2 = 放着替換記錄的寄存器。</summary>
    Update,
    /// <summary>p1 = 游標，刪掉當前行。</summary>
    Delete,
    Le,
    Ge,
    Ne,
    /// <summary>寄存器 p1 = 第 p2 個綁定值，下標從 0 起。</summary>
    Variable,
    /// <summary>r[p1] 是 null 則跳到 p2。</summary>
    IfNull,
    /// <summary>r[p1] 不是 null 則跳到 p2。</summary>
    NotNull,
    /// <summary>文本 r[p1] 匹配模式 r[p3 低 16 位] 則跳到 p2。p3 高 16 位是 ESCAPE 字元，0 表示沒有。</summary>
    Like,
    /// <summary>r[p3] = r[p1] || r[p2]。任一側是 null 則結果是 null。</summary>
    Concat,
    Add,
    Sub,
    Mul,
    Div,
    /// <summary>把常量池 p2 裡的 double 裝入寄存器 p1。</summary>
    Real,
    /// <summary>r[p3] = r[p1] 為 null 時取 r[p2]，否則取 r[p1]。</summary>
    IfNullValue,
    /// <summary>r[p1] = 當前 UTC 時間，格式 yyyy-MM-dd HH:mm:ss。</summary>
    Now,
    /// <summary>游標 p1 按主鍵點查。鍵從 r[p3] 起。找不到跳到 p2。</summary>
    SeekPk,
    /// <summary>游標 p1 按二級索引點查。鍵從 r[p3] 起；p4 是常量池裡的列下標。</summary>
    SeekIdx,
    /// <summary>游標 p1 在 SeekIdx 命中列表上前進；還有行則跳到 p2。</summary>
    NextIdx,
    AggCount,
    AggMax,
    AggSum,
    Sort,
    Limit,
    Group,
    AggCountDistinct,
    AggCard,
    Cast,
    Abs,
    Left,
    Rtrim,
    Ltrim,
    Trim,
    GroupTemplate,
    GroupLoad,
    GroupStore,
    GroupNext
}
