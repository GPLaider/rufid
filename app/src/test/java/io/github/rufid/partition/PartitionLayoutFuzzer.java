package io.github.rufid.partition;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Round-trip valid, in-memory partition plans through the MBR and GPT encoders. */
public final class PartitionLayoutFuzzer {
    private static final int SECTOR = 512;
    private static final long MIB = 1024L * 1024L;
    private static final long MBR_LIMIT = 1L << 32;

    private PartitionLayoutFuzzer() {}

    // Keep this target runnable with just the planner, Kotlin runtime and Jazzer.
    private static void assertEquals(long expected, long actual) {
        if (expected != actual) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    public static void fuzzerTestOneInput(FuzzedDataProvider input) {
        boolean gpt = input.consumeBoolean();
        int count = input.consumeInt(1, gpt ? 128 : 4);
        // Leave room for the largest generated layout, including alignment and GPT metadata.
        long sectors = input.consumeBoolean()
                ? MBR_LIMIT + input.consumeInt(-1, 1)
                : input.consumeLong(32 * 1024 * MIB / SECTOR, 1L << 34);
        long capacity = sectors * SECTOR;
        List<MultiPartitionSpec> specs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long bytes = i == count - 1 ? capacity : input.consumeLong(4 * MIB, 128 * MIB);
            specs.add(new MultiPartitionSpec(FileSystemType.Ntfs, "VOL" + i, bytes, i == 0));
        }

        MultiPartitionPlanner planner = MultiPartitionPlanner.INSTANCE;
        PartitionTableType table = gpt ? PartitionTableType.Gpt : PartitionTableType.Mbr;
        MultiPartitionPlan plan = planner.create(capacity, SECTOR, table, specs);
        assertEquals(count, plan.getPartitions().size());
        byte[] entries = gpt
                ? planner.buildGptBundle(plan, guid(0), index -> guid(index + 1)).getEntries()
                : planner.buildMbrSector(plan);
        ByteBuffer encoded = ByteBuffer.wrap(entries).order(ByteOrder.LITTLE_ENDIAN);

        // The last volume fills the addressable space. GPT reserves a backup
        // header and 32 sectors of entries. MBR addresses at most 2^32 sectors.
        long end = gpt ? sectors - 33 : Math.min(sectors, MBR_LIMIT);
        long cursor = MIB / SECTOR;
        for (int i = 0; i < count; i++) {
            long length = i == count - 1
                    ? end - cursor
                    : (specs.get(i).getSizeBytes() / MIB) * (MIB / SECTOR);
            PartitionPlan part = plan.getPartitions().get(i).getPlan();
            assertEquals(cursor, part.getStartSector());
            assertEquals(length, part.getSectorCount());
            if (gpt) {
                int offset = 128 * i;
                assertEquals(cursor, encoded.getLong(offset + 32));
                assertEquals(cursor + length - 1, encoded.getLong(offset + 40));
            } else {
                int offset = 446 + 16 * i;
                assertEquals(cursor, Integer.toUnsignedLong(encoded.getInt(offset + 8)));
                assertEquals(length, Integer.toUnsignedLong(encoded.getInt(offset + 12)));
            }
            cursor += length;
        }
        assertEquals(end, cursor);
    }

    private static byte[] guid(int value) {
        return ByteBuffer.allocate(16).putInt(value + 1).array();
    }
}
