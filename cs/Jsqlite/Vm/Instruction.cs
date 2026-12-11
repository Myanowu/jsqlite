namespace Myano.Jsqlite.Vm;

public sealed record Instruction(Opcode Op, int P1, int P2, int P3, int P4)
{
    public Instruction(Opcode op, int p1, int p2, int p3) : this(op, p1, p2, p3, 0) {}

    public override string ToString() =>
        P4 == 0 ? $"{Op} {P1} {P2} {P3}" : $"{Op} {P1} {P2} {P3} {P4}";
}
