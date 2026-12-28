package com.atelier.android;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.*;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** A synthetic scene larger than the test heap. No Android runtime or game files required. */
public final class StageMemoryTest {
    private static final int MIB = 1 << 20, RESOURCE = 100 * MIB + 37;
    private final int size, faceBytes;
    private final boolean compatible;

    private StageMemoryTest(int size, boolean compatible) {
        this.size = size;
        this.compatible = compatible;
        this.faceBytes = compatible ? size * size * 4 : size * size / 2;
    }
    private static final byte[] INPUT_KEY = {4, 7, 8};
    private static final byte[] PLAIN = {0};
    private static final String SCENE = "test.assets";

    private static UnityTree.Node node(String type, String name, UnityTree.Node... children) {
        UnityTree.Node n = new UnityTree.Node();
        n.type = type;
        n.name = name;
        n.size = type.equals("int") || type.equals("float") ? 4 : type.equals("SInt64") ? 8 : -1;
        Collections.addAll(n.children, children);
        return n;
    }

    private static UnityTree.Node integer(String name) { return node("int", name); }
    private static UnityTree.Node pointer(String name) {
        return node("PPtr", name, integer("m_FileID"), node("SInt64", "m_PathID"));
    }
    private static UnityTree.Node properties(String name, UnityTree.Node second) {
        return node("Array", name, integer("size"), node("pair", "data", node("string", "first"), second));
    }

    private static int string(ByteBuffer strings, String s) {
        int start = strings.position();
        strings.put(s.getBytes(StandardCharsets.UTF_8)).put((byte)0);
        return start;
    }

    private static void describe(ByteBuffer meta, ByteBuffer strings, UnityTree.Node n, int level) {
        int start = meta.position();
        meta.putShort((short)1).put((byte)level).put((byte)0);
        meta.putInt(string(strings, n.type)).putInt(string(strings, n.name)).putInt(n.size);
        meta.position(start + 32);
        for (UnityTree.Node child : n.children) describe(meta, strings, child, level + 1);
    }

    // Unsorted IDs exercise directory remapping, including the unchanged sentinel.
    private static byte[] scene() throws IOException {
        UnityTree.Node[] schema = {
            node("RenderSettings", "Base", pointer("m_SkyboxMaterial")),
            node("Cubemap", "Base", node("string", "m_Name"), integer("m_Width"), integer("m_Height"),
                 integer("m_TextureFormat"), integer("m_MipCount"), integer("m_ImageCount"),
                 integer("m_CompleteImageSize"), integer("m_ColorSpace"), node("TypelessData", "image data"),
                 node("StreamingInfo", "m_StreamData", node("SInt64", "offset"), integer("size"), node("string", "path")),
                 node("Settings", "m_TextureSettings", integer("m_FilterMode"))),
            node("Material", "Base", pointer("m_Shader"), node("Properties", "m_SavedProperties",
                 properties("m_TexEnvs", node("Env", "second", pointer("m_Texture"),
                            node("Vector", "m_Scale", node("float", "x"), node("float", "y")))),
                 properties("m_Floats", node("float", "second")),
                 properties("m_Colors", node("Color", "second", node("float", "r"), node("float", "g"),
                            node("float", "b"), node("float", "a"))))),
            integer("sentinel")
        };
        int[] types = {104, 89, 21, 1}, ids = {41, 13, 71, 27};
        ByteBuffer meta = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
        meta.position(48);
        meta.put((byte)0).putInt(0).put((byte)1).putInt(types.length);
        for (int i = 0; i < types.length; i++) {
            meta.putInt(types[i]).put((byte)0).putShort((short)-1).put(new byte[16]);
            ByteBuffer strings = ByteBuffer.allocate(2048);
            int counts = meta.position();
            meta.position(counts + 8);
            describe(meta, strings, schema[i], 0);
            meta.putInt(counts, (meta.position() - counts - 8) / 32).putInt(counts + 4, strings.position());
            meta.put(strings.flip()).putInt(0);
        }
        meta.putInt(ids.length);
        ByteBuffer objects = ByteBuffer.allocate(1024);
        for (int i = 0; i < ids.length; i++) {
            UnityTree.Value value = UnityTree.empty(schema[i]);
            if (types[i] == 1) value.number(0x1234abcd);
            if (types[i] == 89) value.get("image data").bytes = new byte[24];
            byte[] raw = UnityTree.write(value);
            meta.position(BundleArchive.align(meta.position(), 4));
            objects.position(BundleArchive.align(objects.position(), 8));
            meta.putLong(ids[i]).putLong(objects.position()).putInt(raw.length).putInt(i);
            objects.put(raw);
        }
        meta.putInt(0).putInt(0).putInt(0).put((byte)0);
        int size = meta.position() - 48, offset = BundleArchive.align(meta.position(), 16);
        meta.position(offset);
        meta.put(objects.flip());
        meta.order(ByteOrder.BIG_ENDIAN).putInt(8, 22).putInt(20, size).putLong(24, meta.position()).putLong(32, offset);
        return Arrays.copyOf(meta.array(), meta.position());
    }

    private static byte[] header() throws IOException {
        byte[] data = scene();
        int total = data.length + RESOURCE;
        ByteArrayOutputStream dir = new ByteArrayOutputStream(), raw = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(dir), out = new DataOutputStream(raw);
        d.write(new byte[16]); d.writeInt(1); d.writeInt(total); d.writeInt(total); d.writeShort(0);
        d.writeInt(2);
        d.writeLong(0); d.writeLong(data.length); d.writeInt(4); d.writeBytes(SCENE + "\0");
        d.writeLong(data.length); d.writeLong(RESOURCE); d.writeInt(0); d.writeBytes("test.resS\0");
        out.writeBytes("UnityFS\0"); out.writeInt(8); out.writeBytes("Unity\0test\0");
        int start = BundleArchive.align(raw.size() + 20, 16);
        out.writeLong(start + dir.size() + total);
        out.writeInt(dir.size()); out.writeInt(dir.size()); out.writeInt(64);
        out.write(new byte[start - raw.size()]); dir.writeTo(out); out.write(data);
        return raw.toByteArray();
    }

    private static byte[] hash(RandomAccessFile f, long count) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[65536];
        while (count > 0) {
            int n = (int)Math.min(count, block.length);
            f.readFully(block, 0, n);
            md.update(block, 0, n);
            count -= n;
        }
        return md.digest();
    }

    private static int le(RandomAccessFile f) throws IOException { return Integer.reverseBytes(f.readInt()); }

    private void rebuild(DiskBundle b, File faces, OutputStream out) throws IOException {
        new StageResources(b).rebuildTo(new StageResources.Ref(SCENE, 26), faces, size, compatible, 1, 0, false, out);
    }

    private void verify(File file, long seed, File cache, File faces, byte[] pixels, byte[] resource, byte[] first)
            throws Exception {
        try (DiskBundle b = new DiskBundle(new FileInputStream(file), PLAIN, seed, cache)) {
            DiskBundle.Part p = b.parts.get(0), side = b.parts.get(1);
            assert b.parts.size() == 2 && p.name.equals(SCENE) && p.flags == 4;
            assert side.name.equals("test.resS") && side.size == RESOURCE && side.flags == 0;
            RandomAccessFile f = b.data;
            f.seek(side.offset);
            assert Arrays.equals(hash(f, side.size), resource);
            SerializedAssets meta = b.metadata(p);
            assert meta.objects.size() == 4;
            Set<Long> ids = new HashSet<>(List.of(41L, 13L, 71L, 27L));
            for (SerializedAssets.Entry e : meta.objects) {
                assert ids.remove(e.id) && e.start % 8 == 0;
                if (e.type == 89) {
                    // Read the fields on both sides of the pixel stream without buffering it.
                    assert e.id == 13;
                    f.seek(p.offset + e.start);
                    int nameLength = le(f);
                    assert nameLength == "CraftStageBackdrop".length();
                    byte[] name = new byte[nameLength];
                    f.readFully(name);
                    assert new String(name, StandardCharsets.UTF_8).equals("CraftStageBackdrop");
                    f.skipBytes((-name.length) & 3);
                    for (int expected : new int[]{size, size, compatible ? 4 : 34, 1, 6, faceBytes, 1, faceBytes*6})
                        assert le(f) == expected;
                    assert Arrays.equals(hash(f, faceBytes*6), pixels);
                    assert f.readLong() == 0 && le(f) == 0 && le(f) == 0 && le(f) == 1;
                    assert f.getFilePointer() == p.offset + e.start + e.length;
                } else {
                    UnityTree.Value v = UnityTree.read(e.schema, b.object(p, e));
                    if (e.type == 104) assert e.id == 41 && v.get("m_SkyboxMaterial").get("m_PathID").number() == 71;
                    else if (e.type == 1) assert e.id == 27 && v.number() == 0x1234abcd;
                    else {
                        assert e.type == 21 && e.id == 71 && v.get("m_Shader").get("m_PathID").number() == 26;
                        assert v.get("m_SavedProperties").get("m_TexEnvs").children.get(0)
                                .get("second").get("m_Texture").get("m_PathID").number() == 13;
                    }
                }
            }
            // A re-import must also replace the already embedded cubemap.
            MessageDigest second = MessageDigest.getInstance("SHA-256");
            try (OutputStream sink = new DigestOutputStream(OutputStream.nullOutputStream(), second)) {
                rebuild(b, faces, sink);
            }
            assert Arrays.equals(first, second.digest()) : "second rebuild changed the bundle";
        }
    }

    private void verifyPackage(File output, File cache, File faces, byte[] pixels, byte[] resource, byte[] first)
            throws Exception {
        assert output.length() > 192L * MIB;
        final String member = "payload/0.dat", sha256 = HexFormat.of().formatHex(first);
        final long limit = 2048L * MIB, used = limit - output.length(), newSeed = 0x1020304050607080L;
        File archive = File.createTempFile("stage-import-", ".zip", output.getParentFile());
        try {
            try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(archive)))) {
                out.setLevel(Deflater.BEST_SPEED);
                out.putNextEntry(new ZipEntry(member));
                Files.copy(output.toPath(), out);
                out.closeEntry();
            }
            try (ZipFile zip = new ZipFile(archive)) {
                // With a recipe the original scene is validated but never materialized.
                long total = StagePackage.prepare(zip, member, sha256, used, null, PLAIN, 0, newSeed, cache);
                assert total == limit;
                assert cache.list().length == 0;
                try {
                    StagePackage.prepare(zip, member, sha256, used + 1, null, PLAIN, 0, newSeed, cache);
                    throw new AssertionError("accepted a package one byte above the total limit");
                } catch (IOException expected) { assert cache.list().length == 0; }
                try {
                    StagePackage.prepare(zip, member, "0".repeat(64), used, null, PLAIN, 0, newSeed, cache);
                    throw new AssertionError("accepted a scene with the wrong SHA-256");
                } catch (IOException expected) { assert cache.list().length == 0; }

                // Legacy packages carry only the scene. Read the result with the destination seed.
                File rebound = File.createTempFile("stage-rebound-", ".dat", output.getParentFile());
                try {
                    total = StagePackage.prepare(zip, member, sha256, 123, rebound, PLAIN, 0, newSeed, cache);
                    assert total == 123 + output.length() && rebound.length() == output.length();
                    assert cache.list().length == 0;
                    verify(rebound, newSeed, cache, faces, pixels, resource, first);
                } finally {
                    Files.deleteIfExists(rebound.toPath());
                }
            }
        } finally {
            Files.deleteIfExists(archive.toPath());
        }
        System.out.println("PASS stage ZIP >192 MiB, recipe validation, legacy rebind, digest and total limit");
    }

    public static void main(String[] args) throws Exception {
        if (!StageMemoryTest.class.desiredAssertionStatus()) throw new IllegalStateException("Use -ea");
        File root = new File(args[0]);
        new StageMemoryTest(1024, true).run(root);
        new StageMemoryTest(2048, false).run(root);
        new StageMemoryTest(2048, true).run(root);
    }

    private void run(File root) throws Exception {
        File cache = Files.createTempDirectory(root.toPath(), "cache").toFile();
        byte[] prefix = header();
        TextureBundle.crypt(prefix, INPUT_KEY, 0);
        try (DiskBundle ignored = new DiskBundle(new ByteArrayInputStream(prefix), INPUT_KEY, 0, cache)) {
            throw new AssertionError("truncated scene accepted");
        } catch (IOException expected) { assert cache.list().length == 0; }
        File faces = File.createTempFile("faces-", ".dat", root), output = File.createTempFile("stage-", ".dat", root);
        MessageDigest pixels = MessageDigest.getInstance("SHA-256"), resource = MessageDigest.getInstance("SHA-256");
        try {
            try (OutputStream out = new DigestOutputStream(new FileOutputStream(faces), pixels)) {
                byte[] chunk = new byte[65536];
                Random r = new Random(42);
                for (int i = 0; i < faceBytes*6 / chunk.length; i++) { r.nextBytes(chunk); out.write(chunk); }
            }
            InputStream tail = new InputStream() {
                int remaining = RESOURCE;
                int mask() { return INPUT_KEY[((prefix.length + RESOURCE - remaining) / 8) % INPUT_KEY.length]; }
                public int read() {
                    if (remaining == 0) return -1;
                    int xor = mask();
                    resource.update((byte)--remaining);
                    return (remaining & 255) ^ xor;
                }
                public int read(byte[] dst, int off, int len) {
                    if (len == 0) return 0;
                    if (remaining == 0) return -1;
                    int n = Math.min(remaining, len);
                    for (int i = 0; i < n; i++) dst[off + i] = (byte)(remaining - i - 1);
                    resource.update(dst, off, n);
                    for (int i = 0; i < n; i++) { dst[off + i] ^= mask(); remaining--; }
                    return n;
                }
            };
            MessageDigest first = MessageDigest.getInstance("SHA-256");
            try (InputStream src = new SequenceInputStream(new ByteArrayInputStream(prefix), tail);
                 DiskBundle b = new DiskBundle(src, INPUT_KEY, 0, cache);
                 OutputStream out = new DigestOutputStream(new FileOutputStream(output), first)) {
                rebuild(b, faces, out);
            }
            assert cache.list().length == 0;
            byte[] pixelHash = pixels.digest(), resourceHash = resource.digest(), originalHash = first.digest();
            verify(output, 0, cache, faces, pixelHash, resourceHash, originalHash);
            if (size == 2048 && compatible)
                verifyPackage(output, cache, faces, pixelHash, resourceHash, originalHash);
            assert cache.list().length == 0;
            System.out.println("PASS stage streaming, 100 MiB resS, " + faceBytes*6/MIB + " MiB cubemap, byte-identical re-import, cleanup");
        } finally {
            Files.deleteIfExists(output.toPath());
            Files.deleteIfExists(faces.toPath());
            Files.delete(cache.toPath());
        }
    }
}
