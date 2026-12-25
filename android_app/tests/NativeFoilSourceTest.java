package com.atelier.android;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Synthetic program records, with and without alignment padding. No game data. */
public final class NativeFoilSourceTest {
    private static void invalid(byte[] bytes, int start, int length) {
        try {
            NativeFoil.glsl(bytes, start, length);
            throw new AssertionError("Accepted a source outside its program record");
        } catch (IOException expected) {
            // The parser must reject the record before reading adjacent data.
        }
    }

    public static void main(String[] args) throws Exception {
        final int start = 8;
        for (int extra = 0; extra < 4; extra++) {
            String expected = "#ifdef VERTEX\n#endif\n" + "   ".substring(0, extra);
            byte[] text = expected.getBytes(StandardCharsets.UTF_8);
            ByteBuffer data = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN);
            data.position(start);
            data.putInt(text.length).put(text);
            int end = data.position();
            while ((data.position() & 3) != 0) data.put((byte) 0);
            data.putInt(0x19);
            byte[] record = data.array();
            if (!expected.equals(NativeFoil.glsl(record, start, data.position() - start))) {
                throw new AssertionError("Included the following metadata or lost text");
            }
            invalid(record, start, end - start - 1);
            invalid(record, -1, record.length);
            invalid(record, start, Integer.MAX_VALUE);
            data.putInt(start, -1);
            invalid(record, start, data.position() - start);
            data.putInt(start, Integer.MAX_VALUE);
            invalid(record, start, data.position() - start);
            Arrays.fill(record, (byte) 0);
            invalid(record, start, data.position() - start);
        }
        System.out.println("PASS GLES length, alignment and record bounds");
    }
}

