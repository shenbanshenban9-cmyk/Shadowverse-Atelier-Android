package com.atelier.android;

import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONObject;

/** app_process regression test with the universal ZIP in a private disposable folder. */
public final class LeaderLibraryTest {
    public static void main(String[] args) throws Exception {
        File root = new File(args[0]).getCanonicalFile();
        if (!root.getPath().matches("/data/local/tmp/atelier-classic-qa-[a-zA-Z0-9-]+"))
            throw new IOException("Use a dedicated fixture");
        File base = Files.createTempDirectory(root.toPath(), "stage-").toFile();
        try {
            if (LeaderLibrary.location(base).exists()) throw new IOException("Expected an empty library");
            long start = System.currentTimeMillis();
            int count;
            try (InputStream in = new FileInputStream(new File(root, "library.zip"))) {
                count = LeaderLibrary.install(base, in);
            }
            if (count != Integer.parseInt(args[1])) throw new IOException("Wrong roster");
            File dest = LeaderLibrary.location(base);
            byte[] manifest = Files.readAllBytes(new File(dest, "library.json").toPath());
            JSONObject files = new JSONObject(new String(manifest, StandardCharsets.UTF_8)).getJSONObject("files");
            int checked = 0;
            for (java.util.Iterator<String> it = files.keys(); it.hasNext();) {
                String name = it.next();
                File entry = new File(dest, name);
                if (name.endsWith(".acb")) {
                    if (entry.exists()) throw new IOException("Unexpected PC audio");
                } else {
                    if (!entry.isFile() || entry.length() == 0) throw new IOException("Missing " + name);
                    checked++;
                }
            }
            System.out.println("Installed " + count + " leaders, " + checked + " files, " +
                               (System.currentTimeMillis() - start) + " ms");
            ByteArrayOutputStream bad = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bad)) {
                zip.putNextEntry(new ZipEntry("catalog.json"));
                zip.write("[]".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
                zip.putNextEntry(new ZipEntry("library.json"));
                zip.write("{\"format\":\"atelier-classic-v1\",\"files\":{\"catalog.json\":\"bad\"}}".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            try {
                LeaderLibrary.install(base, new ByteArrayInputStream(bad.toByteArray()));
                throw new AssertionError("Accepted corrupt archive");
            } catch (IOException expected) {
                if (!expected.getMessage().contains("校验失败")) throw expected;
            }
            if (!java.util.Arrays.equals(manifest, Files.readAllBytes(new File(dest, "library.json").toPath())))
                throw new IOException("Lost existing library");
            System.out.println("PASS invalid ZIP rejected, previous library retained");
        } finally {
            LeaderEngine.erase(base);
        }
    }
}
