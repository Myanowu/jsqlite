namespace Myano.Jsqlite.Vm;

public sealed class Program
{
    private readonly Instruction[] _instructions;
    private readonly object?[] _constants;
    private readonly int[] _groupRegisters;
    private readonly int[] _conflictColumns;

    public Program(
        IReadOnlyList<Instruction> instructions,
        IReadOnlyList<object?> constants,
        IReadOnlyList<string> resultColumns,
        int registerCount)
        : this(
            instructions,
            constants,
            resultColumns,
            registerCount,
            Array.Empty<OrderKey>(),
            Array.Empty<int>(),
            -1,
            -1,
            InsertMode.Append,
            Array.Empty<int>(),
            -1) {}

    public Program(
        IReadOnlyList<Instruction> instructions,
        IReadOnlyList<object?> constants,
        IReadOnlyList<string> resultColumns,
        int registerCount,
        IReadOnlyList<OrderKey> orderKeys,
        int[] groupRegisters,
        int limitRegister,
        int offsetRegister,
        InsertMode insertMode,
        int[] conflictColumns,
        int insertDone)
    {
        _instructions = instructions.ToArray();
        _constants = constants.ToArray();
        ResultColumns = resultColumns.ToArray();
        RegisterCount = registerCount;
        OrderKeys = orderKeys.ToArray();
        _groupRegisters = (int[])groupRegisters.Clone();
        LimitRegister = limitRegister;
        OffsetRegister = offsetRegister;
        InsertMode = insertMode;
        _conflictColumns = (int[])conflictColumns.Clone();
        InsertDone = insertDone;
    }

    public int InstructionCount => _instructions.Length;

    public IReadOnlyList<string> ResultColumns { get; }

    public int RegisterCount { get; }

    public IReadOnlyList<OrderKey> OrderKeys { get; }

    public int LimitRegister { get; }

    public int OffsetRegister { get; }

    public InsertMode InsertMode { get; }

    public int InsertDone { get; }

    public Instruction InstructionAt(int index) => _instructions[index];

    public IReadOnlyList<Instruction> Instructions => _instructions;

    public object? Constant(int index) => _constants[index];

    public IReadOnlyList<object?> Constants => _constants.ToArray();

    public int[] GroupRegisters() => (int[])_groupRegisters.Clone();

    public int[] ConflictColumns() => (int[])_conflictColumns.Clone();

    public IReadOnlyList<Opcode> Opcodes => _instructions.Select(instruction => instruction.Op).ToArray();

    public override string ToString()
    {
        var text = new System.Text.StringBuilder();
        for (var i = 0; i < _instructions.Length; i++)
        {
            text.Append(i).Append(": ").Append(_instructions[i]).Append('\n');
        }

        return text.ToString();
    }
}
