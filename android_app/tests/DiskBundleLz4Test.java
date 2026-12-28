package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;

/** Standalone JVM test. Pass an empty temporary directory and use -ea. */
public final class DiskBundleLz4Test {
    private static byte[] bundle(boolean tail, byte[] last, int size) throws IOException {
        // The first block exceeds the copy buffer. Shorter blocks must not
        // consume its leftover bytes, even after an uncompressed block.
        int large = 70000;
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(0xf0);
        int remaining = large - 15;
        while (remaining >= 255) { payload.write(255); remaining -= 255; }
        payload.write(remaining);
        payload.write(new byte[large]);
        ByteArrayOutputStream directory = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(directory);
        d.write(new byte[16]); d.writeInt(3);
        d.writeInt(large); d.writeInt(payload.size()); d.writeShort(2);
        d.writeInt(1); d.writeInt(1); d.writeShort(0);
        d.writeInt(size); d.writeInt(last.length); d.writeShort(3);
        d.writeInt(1); d.writeLong(0); d.writeLong(large + 1L + size);
        d.writeInt(0); d.writeBytes("mixed\0");
        payload.write('!'); payload.write(last);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeBytes("UnityFS\0"); out.writeInt(8); out.writeBytes("Unity\0test\0");
        int header = BundleArchive.align(bytes.size() + 20, 16);
        out.writeLong(header + directory.size() + payload.size());
        out.writeInt(directory.size()); out.writeInt(directory.size()); out.writeInt(tail ? 192 : 64);
        out.write(new byte[header - bytes.size()]);
        if (!tail) directory.writeTo(out);
        payload.writeTo(out);
        if (tail) directory.writeTo(out);
        return bytes.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        if (!DiskBundleLz4Test.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        File cache = Files.createTempDirectory(new File(args[0]).toPath(), "blocks-").toFile();
        try {
            byte[] valid = {0x10, 'A', 1, 0, 0x50, 1, 2, 3, 4, 5};
            byte[] expected = {'A', 'A', 'A', 'A', 'A', 1, 2, 3, 4, 5};
            byte[] offset = new byte[valid.length + 5];
            System.arraycopy(valid, 0, offset, 5, valid.length);
            assert Arrays.equals(MasterTable.unpackLz4(offset, 5, expected.length), expected);
            for (boolean tail : new boolean[]{false, true}) {
                byte[] input = bundle(tail, valid, expected.length);
                try (DiskBundle b = new DiskBundle(new ByteArrayInputStream(input), new byte[]{0}, 0, cache)) {
                    assert b.data.length() == 70001 + expected.length;
                    b.data.seek(70000);
                    assert b.data.read() == '!';
                    byte[] actual = new byte[expected.length];
                    b.data.readFully(actual);
                    assert Arrays.equals(actual, expected);
                    // The marker straddles two reads. The fourth A is outside the object.
                    SerializedAssets.Entry item = new SerializedAssets.Entry(1, 48, 0, 69997, 7);
                    byte[] scratch = new byte[4];
                    assert b.contains(b.parts.get(0), item, new byte[]{'!', 'A', 'A'}, scratch);
                    assert !b.contains(b.parts.get(0), item, new byte[]{'A', 'A', 'A', 'A'}, scratch);
                }
                for (int[] bounds : new int[][]{{9, 10}, {3, 10}, {10, 9}, {10, 11}, {10, (16 << 20) + 1}}) {
                    byte[] damaged = bundle(tail, Arrays.copyOf(valid, bounds[0]), bounds[1]);
                    try (DiskBundle ignored = new DiskBundle(new ByteArrayInputStream(damaged), new byte[]{0}, 0, cache)) {
                        throw new AssertionError("Accepted bad block " + Arrays.toString(bounds));
                    } catch (IOException expectedError) {
                        assert cache.list().length == 0;
                    }
                }
            }
        } finally {
            Files.delete(cache.toPath());
        }
        System.out.println("PASS mixed LZ4 block sizes, directory placement, bounds and cleanup");
    }
}
