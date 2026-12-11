using System.Text;
using Myano.Jsqlite.Sql;
using Myano.Jsqlite.Store;

namespace Myano.Jsqlite.Format;

/// <summary>
/// 與 Java <c>Btree</c> / <c>RecordCodec</c> / <c>SqliteReader</c> 相同的 sqlite3 頁面格式。
/// 頁大小 4096，UTF-8。Java 的 <c>Database.open</c> 直接讀這個檔。
/// </summary>
internal static class SqliteFormat
{
    internal const int PageSize = 4096;
    private const int HeaderSize = 100;
    private static readonly byte[] Magic = Encoding.ASCII.GetBytes("SQLite format 3\0");

    internal static bool IsSqlite(ReadOnlySpan<byte> file) =>
        file.Length >= Magic.Length && file.StartsWith(Magic);

    internal static byte[] Write(IReadOnlyList<MemSnapshot> tables)
    {
        var image = new Image();
        var master = new List<MasterRow>();
        foreach (var table in tables)
        {
            var cells = new List<LeafCell>();
            for (var row = 0; row < table.Rows.Count; row++)
            {
                cells.Add(new LeafCell(row + 1L, EncodeRecord(table.Rows[row])));
            }

            var root = WriteTable(image, cells);
            master.Add(new MasterRow("table", table.Name, table.Name, root, table.Sql));
        }

        WriteMaster(image, master);
        PutU32(image.Page(1), 28, image.PageCount);
        var file = new byte[image.PageCount * PageSize];
        for (var i = 0; i < image.PageCount; i++)
        {
            Buffer.BlockCopy(image.Page(i + 1), 0, file, i * PageSize, PageSize);
        }

        return file;
    }

    internal static List<LoadedTable> Read(byte[] file)
    {
        if (!IsSqlite(file))
        {
            throw new StorageException("not a sqlite database");
        }

        var pageSize = U16(file, 16);
        if (pageSize == 1)
        {
            pageSize = 65536;
        }

        if (pageSize != PageSize)
        {
            throw new StorageException("unsupported sqlite page size " + pageSize);
        }

        var pageCount = U32(file, 28);
        var encoding = U32(file, 56);
        if (encoding != 1)
        {
            throw new StorageException("only UTF-8 sqlite databases can be opened");
        }

        if (pageCount < 1 || (long)pageCount * pageSize != file.Length)
        {
            throw new StorageException("sqlite page count does not match the file");
        }

        var usable = pageSize - file[20];
        var tables = new List<LoadedTable>();
        foreach (var entry in ReadMaster(file, usable, pageCount))
        {
            if (!string.Equals(entry.Type, "table", StringComparison.Ordinal) || entry.Root <= 1 || entry.Sql == null)
            {
                continue;
            }

            var rows = new List<object?[]>();
            foreach (var record in ReadTable(file, entry.Root, usable, pageCount))
            {
                rows.Add(record);
            }

            tables.Add(new LoadedTable(entry.Name ?? "", entry.Sql ?? "", rows));
        }

        return tables;
    }

    private static int WriteTable(Image image, List<LeafCell> cells)
    {
        var groups = Pack(cells, 0);
        if (groups.Count == 1)
        {
            var page = image.Allocate();
            WriteLeaf(image.Page(page), groups[0], 0, image);
            return page;
        }

        var children = new List<ChildRef>(groups.Count);
        foreach (var group in groups)
        {
            var page = image.Allocate();
            WriteLeaf(image.Page(page), group, 0, image);
            children.Add(new ChildRef(page, group[0].RowId));
        }

        return WriteInteriorRoot(image, children, 0);
    }

    private static void WriteMaster(Image image, List<MasterRow> rows)
    {
        var cells = new List<LeafCell>();
        for (var i = 0; i < rows.Count; i++)
        {
            var row = rows[i];
            cells.Add(new LeafCell(i + 1L, EncodeRecord(new object?[] { row.Type, row.Name, row.Table, (long)row.Root, row.Sql })));
        }

        var groups = Pack(cells, HeaderSize);
        if (groups.Count == 1)
        {
            WriteLeaf(image.Page(1), groups[0], HeaderSize, image);
            return;
        }

        var children = new List<ChildRef>(groups.Count);
        foreach (var group in groups)
        {
            var page = image.Allocate();
            WriteLeaf(image.Page(page), group, 0, image);
            children.Add(new ChildRef(page, group[0].RowId));
        }

        var level = children;
        while (!FitsInterior(level, HeaderSize))
        {
            level = PackInteriorLevel(image, level, 0);
        }

        WriteInterior(image.Page(1), level, HeaderSize);
    }

    private static int WriteInteriorRoot(Image image, List<ChildRef> children, int headerAt)
    {
        var level = children;
        while (level.Count > 1 && !FitsInterior(level, headerAt))
        {
            level = PackInteriorLevel(image, level, headerAt);
        }

        if (level.Count == 1)
        {
            return level[0].Page;
        }

        var page = image.Allocate();
        WriteInterior(image.Page(page), level, headerAt);
        return page;
    }

    private static List<ChildRef> PackInteriorLevel(Image image, List<ChildRef> children, int headerAt)
    {
        if (children.Count < 2)
        {
            return children;
        }

        var next = new List<ChildRef>();
        var i = 0;
        while (i < children.Count)
        {
            var take = 2;
            while (take < children.Count - i && FitsInterior(children.GetRange(i, take + 1), headerAt))
            {
                take++;
            }

            if (!FitsInterior(children.GetRange(i, take), headerAt))
            {
                throw new SqlException("interior page cannot hold two children");
            }

            var batch = children.GetRange(i, take);
            var page = image.Allocate();
            WriteInterior(image.Page(page), batch, headerAt);
            next.Add(new ChildRef(page, batch[0].FirstKey));
            i += take;
        }

        return next;
    }

    private static bool FitsInterior(List<ChildRef> children, int headerAt)
    {
        if (children.Count <= 1)
        {
            return true;
        }

        var cellCount = children.Count - 1;
        var payload = 0;
        for (var i = 0; i < cellCount; i++)
        {
            payload += 4 + PutVarint(children[i + 1].FirstKey).Length;
        }

        var pointerEnd = headerAt + 12 + cellCount * 2;
        var cursor = PageSize - payload;
        return cursor >= pointerEnd;
    }

    private static List<List<LeafCell>> Pack(List<LeafCell> cells, int headerAt)
    {
        var groups = new List<List<LeafCell>>();
        var current = new List<LeafCell>();
        var used = headerAt + 8;
        foreach (var cell in cells)
        {
            var cost = 2 + OnPage(cell);
            if (current.Count > 0 && used + cost > PageSize)
            {
                groups.Add(current);
                current = new List<LeafCell>();
                used = headerAt + 8;
            }

            current.Add(cell);
            used += cost;
        }

        if (current.Count > 0 || groups.Count == 0)
        {
            groups.Add(current);
        }

        return groups;
    }

    private static int OnPage(LeafCell cell)
    {
        var local = Math.Min(cell.Payload.Length, LocalPayload(PageSize, cell.Payload.Length));
        var size = PutVarint(cell.Payload.Length).Length + PutVarint(cell.RowId).Length + local;
        if (local < cell.Payload.Length)
        {
            size += 4;
        }

        return size;
    }

    private static void WriteLeaf(byte[] page, List<LeafCell> cells, int headerAt, Image image)
    {
        Array.Fill(page, (byte)0, headerAt, page.Length - headerAt);
        var stored = new List<byte[]>(cells.Count);
        foreach (var cell in cells)
        {
            stored.Add(CellBytes(cell, image));
        }

        var cursor = PageSize;
        var offsets = new int[stored.Count];
        for (var i = stored.Count - 1; i >= 0; i--)
        {
            cursor -= stored[i].Length;
            offsets[i] = cursor;
        }

        var pointerEnd = headerAt + 8 + stored.Count * 2;
        if (cursor < pointerEnd)
        {
            throw new SqlException("leaf page ran out of space");
        }

        page[headerAt] = 0x0d;
        PutU16(page, headerAt + 3, stored.Count);
        PutU16(page, headerAt + 5, cursor == PageSize ? PageSize : cursor);
        for (var i = 0; i < stored.Count; i++)
        {
            PutU16(page, headerAt + 8 + i * 2, offsets[i]);
            Buffer.BlockCopy(stored[i], 0, page, offsets[i], stored[i].Length);
        }
    }

    private static byte[] CellBytes(LeafCell cell, Image image)
    {
        var local = Math.Min(cell.Payload.Length, LocalPayload(PageSize, cell.Payload.Length));
        var overflow = 0;
        if (local < cell.Payload.Length)
        {
            overflow = WriteOverflow(image, cell.Payload, local);
        }

        var size = PutVarint(cell.Payload.Length);
        var rowId = PutVarint(cell.RowId);
        var raw = new byte[size.Length + rowId.Length + local + (overflow == 0 ? 0 : 4)];
        var pos = 0;
        Buffer.BlockCopy(size, 0, raw, pos, size.Length);
        pos += size.Length;
        Buffer.BlockCopy(rowId, 0, raw, pos, rowId.Length);
        pos += rowId.Length;
        Buffer.BlockCopy(cell.Payload, 0, raw, pos, local);
        pos += local;
        if (overflow != 0)
        {
            PutU32(raw, pos, overflow);
        }

        return raw;
    }

    private static int WriteOverflow(Image image, byte[] payload, int local)
    {
        var first = 0;
        var previous = 0;
        var offset = local;
        while (offset < payload.Length)
        {
            var pageNumber = image.Allocate();
            var page = image.Page(pageNumber);
            if (previous == 0)
            {
                first = pageNumber;
            }
            else
            {
                PutU32(image.Page(previous), 0, pageNumber);
            }

            var take = Math.Min(PageSize - 4, payload.Length - offset);
            Buffer.BlockCopy(payload, offset, page, 4, take);
            offset += take;
            previous = pageNumber;
        }

        return first;
    }

    private static void WriteInterior(byte[] page, List<ChildRef> children, int headerAt)
    {
        if (children.Count < 2)
        {
            throw new SqlException("interior page needs at least two children");
        }

        var count = children.Count - 1;
        var stored = new List<byte[]>(count);
        for (var i = 0; i < count; i++)
        {
            var key = PutVarint(children[i + 1].FirstKey);
            var cell = new byte[4 + key.Length];
            PutU32(cell, 0, children[i].Page);
            Buffer.BlockCopy(key, 0, cell, 4, key.Length);
            stored.Add(cell);
        }

        Array.Fill(page, (byte)0, headerAt, page.Length - headerAt);
        var cursor = PageSize;
        var offsets = new int[stored.Count];
        for (var i = stored.Count - 1; i >= 0; i--)
        {
            cursor -= stored[i].Length;
            offsets[i] = cursor;
        }

        var pointerEnd = headerAt + 12 + stored.Count * 2;
        if (cursor < pointerEnd)
        {
            throw new SqlException("interior page ran out of space");
        }

        page[headerAt] = 0x05;
        PutU16(page, headerAt + 3, count);
        PutU16(page, headerAt + 5, cursor == PageSize ? PageSize : cursor);
        PutU32(page, headerAt + 8, children[^1].Page);
        for (var i = 0; i < stored.Count; i++)
        {
            PutU16(page, headerAt + 12 + i * 2, offsets[i]);
            Buffer.BlockCopy(stored[i], 0, page, offsets[i], stored[i].Length);
        }
    }

    private static List<object?[]> ReadTable(byte[] file, int pageNumber, int usable, int pageCount)
    {
        var rows = new List<object?[]>();
        ReadTable(file, pageNumber, usable, pageCount, rows);
        return rows;
    }

    private static void ReadTable(byte[] file, int pageNumber, int usable, int pageCount, List<object?[]> sink)
    {
        var header = pageNumber == 1 ? HeaderSize : 0;
        var type = file[PageBase(pageNumber, pageCount) + header];
        var cells = U16(file, PageBase(pageNumber, pageCount) + header + 3);
        if (type == 0x05)
        {
            var right = U32(file, PageBase(pageNumber, pageCount) + header + 8);
            var array = PageBase(pageNumber, pageCount) + header + 12;
            for (var i = 0; i < cells; i++)
            {
                var cell = PageBase(pageNumber, pageCount) + U16(file, array + i * 2);
                ReadTable(file, U32(file, cell), usable, pageCount, sink);
            }

            ReadTable(file, right, usable, pageCount, sink);
            return;
        }

        if (type != 0x0d)
        {
            throw new StorageException("unsupported btree page type " + type + " at page " + pageNumber);
        }

        var pointers = PageBase(pageNumber, pageCount) + header + 8;
        for (var i = 0; i < cells; i++)
        {
            sink.Add(ReadLeaf(file, PageBase(pageNumber, pageCount) + U16(file, pointers + i * 2), usable, pageCount));
        }
    }

    private static object?[] ReadLeaf(byte[] file, int cell, int usable, int pageCount)
    {
        var cursor = cell;
        var payloadSize = (int)Varint(file, ref cursor);
        _ = Varint(file, ref cursor);
        var local = LocalPayload(usable, payloadSize);
        var payload = new byte[payloadSize];
        var stored = Math.Min(local, payloadSize);
        Buffer.BlockCopy(file, cursor, payload, 0, stored);
        cursor += stored;
        if (stored < payloadSize)
        {
            ReadOverflow(file, U32(file, cursor), payload, stored, usable, pageCount);
        }

        return DecodeRecord(payload);
    }

    private static void ReadOverflow(byte[] file, int pageNumber, byte[] payload, int filled, int usable, int pageCount)
    {
        var page = pageNumber;
        var pos = filled;
        while (pos < payload.Length)
        {
            if (page <= 0)
            {
                throw new StorageException("truncated overflow payload");
            }

            var baseAt = PageBase(page, pageCount);
            var next = U32(file, baseAt);
            var take = Math.Min(usable - 4, payload.Length - pos);
            Buffer.BlockCopy(file, baseAt + 4, payload, pos, take);
            pos += take;
            page = next;
        }
    }

    private static List<MasterEntry> ReadMaster(byte[] file, int usable, int pageCount)
    {
        var entries = new List<MasterEntry>();
        foreach (var row in ReadTable(file, 1, usable, pageCount))
        {
            entries.Add(new MasterEntry(
                row.Length > 0 ? row[0]?.ToString() : null,
                row.Length > 1 ? row[1]?.ToString() : null,
                row.Length > 3 ? ToInt(row[3]) : 0,
                row.Length > 4 ? row[4]?.ToString() : null));
        }

        return entries;
    }

    private static int ToInt(object? value) => value switch
    {
        long number => (int)number,
        int number => number,
        double number => (int)number,
        _ => int.Parse(value?.ToString() ?? "0", System.Globalization.CultureInfo.InvariantCulture)
    };

    private static int PageBase(int pageNumber, int pageCount)
    {
        if (pageNumber < 1 || pageNumber > pageCount)
        {
            throw new StorageException("page " + pageNumber + " is outside the database");
        }

        return (pageNumber - 1) * PageSize;
    }

    internal static int LocalPayload(int usable, int payload)
    {
        var maxLocal = usable - 35;
        if (payload <= maxLocal)
        {
            return payload;
        }

        var minLocal = ((usable - 12) * 32 / 255) - 23;
        var split = minLocal + ((payload - minLocal) % (usable - 4));
        return split <= maxLocal ? split : minLocal;
    }

    private static byte[] EncodeRecord(object?[] values)
    {
        using var types = new MemoryStream();
        using var body = new MemoryStream();
        foreach (var value in values)
        {
            switch (value)
            {
                case null:
                    types.WriteByte(0);
                    break;
                case long number:
                    WriteInteger(types, body, number);
                    break;
                case int number:
                    WriteInteger(types, body, number);
                    break;
                case double number:
                    types.WriteByte(7);
                    var bits = BitConverter.DoubleToInt64Bits(number);
                    for (var shift = 56; shift >= 0; shift -= 8)
                    {
                        body.WriteByte((byte)(bits >> shift));
                    }

                    break;
                case string text:
                    var raw = Encoding.UTF8.GetBytes(text);
                    types.Write(PutVarint(raw.Length * 2L + 13));
                    body.Write(raw);
                    break;
                case byte[] blob:
                    types.Write(PutVarint(blob.Length * 2L + 12));
                    body.Write(blob);
                    break;
                default:
                    throw new SqlException("unsupported record value");
            }
        }

        var typeBytes = types.ToArray();
        var width = 1;
        while (PutVarint(typeBytes.Length + width).Length != width)
        {
            width = PutVarint(typeBytes.Length + width).Length;
        }

        using var record = new MemoryStream();
        record.Write(PutVarint(typeBytes.Length + width));
        record.Write(typeBytes);
        record.Write(body.ToArray());
        return record.ToArray();
    }

    private static object?[] DecodeRecord(byte[] payload)
    {
        var cursor = 0;
        var headerSize = (int)Varint(payload, ref cursor);
        var types = new List<long>();
        while (cursor < headerSize)
        {
            types.Add(Varint(payload, ref cursor));
        }

        var values = new object?[types.Count];
        for (var i = 0; i < types.Count; i++)
        {
            values[i] = ReadSerial(payload, ref cursor, types[i]);
        }

        return values;
    }

    private static object? ReadSerial(byte[] payload, ref int cursor, long serial)
    {
        if (serial == 0)
        {
            return null;
        }

        if (serial == 8)
        {
            return 0L;
        }

        if (serial == 9)
        {
            return 1L;
        }

        var length = SerialLength(serial);
        if (cursor + length > payload.Length)
        {
            throw new SqlException("record extends past its payload");
        }

        object value;
        if (serial <= 6)
        {
            value = ReadInteger(payload, cursor, length);
        }
        else if (serial == 7)
        {
            value = ReadReal(payload, cursor);
        }
        else if (serial >= 13 && (serial & 1) == 1)
        {
            value = Encoding.UTF8.GetString(payload, cursor, length);
        }
        else
        {
            var blob = new byte[length];
            Buffer.BlockCopy(payload, cursor, blob, 0, length);
            value = blob;
        }

        cursor += length;
        return value;
    }

    private static int SerialLength(long serial) => (int)serial switch
    {
        1 => 1,
        2 => 2,
        3 => 3,
        4 => 4,
        5 => 6,
        6 or 7 => 8,
        _ => serial >= 12 ? (int)((serial - 12) / 2) : 0
    };

    private static object ReadReal(byte[] payload, int offset)
    {
        var value = BitConverter.Int64BitsToDouble(ReadInteger(payload, offset, 8));
        if (!double.IsNaN(value) && !double.IsInfinity(value) && value == Math.Round(value)
            && value >= long.MinValue && value <= long.MaxValue)
        {
            return (long)value;
        }

        return value;
    }

    private static void WriteInteger(Stream types, Stream body, long number)
    {
        if (number == 0)
        {
            types.WriteByte(8);
            return;
        }

        if (number == 1)
        {
            types.WriteByte(9);
            return;
        }

        var length = 8;
        if (number is >= sbyte.MinValue and <= sbyte.MaxValue)
        {
            length = 1;
        }
        else if (number is >= short.MinValue and <= short.MaxValue)
        {
            length = 2;
        }
        else if (number is >= -0x800000 and <= 0x7fffff)
        {
            length = 3;
        }
        else if (number is >= int.MinValue and <= int.MaxValue)
        {
            length = 4;
        }
        else if (number is >= -0x800000000000L and <= 0x7fffffffffffL)
        {
            length = 6;
        }

        var serial = length switch
        {
            1 => 1,
            2 => 2,
            3 => 3,
            4 => 4,
            6 => 5,
            _ => 6
        };
        types.WriteByte((byte)serial);
        for (var shift = (length - 1) * 8; shift >= 0; shift -= 8)
        {
            body.WriteByte((byte)(number >> shift));
        }
    }

    private static long ReadInteger(byte[] raw, int offset, int length)
    {
        long value = 0;
        for (var i = 0; i < length; i++)
        {
            value = (value << 8) | raw[offset + i];
        }

        var bits = length * 8;
        if (length < 8 && (value & (1L << (bits - 1))) != 0)
        {
            value |= -1L << bits;
        }

        return value;
    }

    private static byte[] PutVarint(long value)
    {
        if (value < 0)
        {
            throw new SqlException("negative varint");
        }

        var temp = new byte[9];
        var n = 0;
        temp[n++] = (byte)(value & 0x7f);
        value >>>= 7;
        while (value > 0 && n < 9)
        {
            temp[n++] = (byte)(value & 0x7f);
            value >>>= 7;
        }

        var output = new byte[n];
        for (var i = 0; i < n; i++)
        {
            output[i] = temp[n - 1 - i];
            if (i < n - 1)
            {
                output[i] |= 0x80;
            }
        }

        return output;
    }

    private static long Varint(byte[] raw, ref int cursor)
    {
        long value = 0;
        for (var i = 0; i < 8; i++)
        {
            var bite = raw[cursor++];
            value = (value << 7) | (uint)(bite & 0x7f);
            if ((bite & 0x80) == 0)
            {
                return value;
            }
        }

        return (value << 8) | raw[cursor++];
    }

    private static int U16(byte[] raw, int offset) => (raw[offset] << 8) | raw[offset + 1];

    private static int U32(byte[] raw, int offset) =>
        (raw[offset] << 24) | (raw[offset + 1] << 16) | (raw[offset + 2] << 8) | raw[offset + 3];

    private static void PutU16(byte[] raw, int offset, int value)
    {
        raw[offset] = (byte)(value >> 8);
        raw[offset + 1] = (byte)value;
    }

    private static void PutU32(byte[] raw, int offset, int value)
    {
        raw[offset] = (byte)(value >> 24);
        raw[offset + 1] = (byte)(value >> 16);
        raw[offset + 2] = (byte)(value >> 8);
        raw[offset + 3] = (byte)value;
    }

    private static byte[] EmptyDatabase()
    {
        var page = new byte[PageSize];
        Buffer.BlockCopy(Magic, 0, page, 0, Magic.Length);
        PutU16(page, 16, PageSize);
        page[18] = 1;
        page[19] = 1;
        page[21] = 64;
        page[22] = 32;
        page[23] = 32;
        PutU32(page, 28, 1);
        PutU32(page, 44, 4);
        PutU32(page, 56, 1);
        page[100] = 0x0d;
        PutU16(page, 105, PageSize);
        return page;
    }

    private sealed class Image
    {
        private readonly List<byte[]> _pages = new() { EmptyDatabase() };

        internal int PageCount => _pages.Count;

        internal int Allocate()
        {
            _pages.Add(new byte[PageSize]);
            return _pages.Count;
        }

        internal byte[] Page(int pageNumber) => _pages[pageNumber - 1];
    }

    private sealed record LeafCell(long RowId, byte[] Payload);

    private sealed record ChildRef(int Page, long FirstKey);

    private sealed record MasterRow(string Type, string Name, string Table, int Root, string Sql);

    private sealed record MasterEntry(string? Type, string? Name, int Root, string? Sql);
}

internal sealed record MemSnapshot(string Name, string Sql, IReadOnlyList<object?[]> Rows);

internal sealed record LoadedTable(string Name, string Sql, List<object?[]> Rows);
