package com.atelier.android;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import java.nio.charset.StandardCharsets;
import java.io.InputStream;

import org.json.JSONArray;
import org.json.JSONObject;

/** Run with an isolated Android resource sample and a desktop export of a custom foil. */
public final class CustomFoilDeviceTest {
    public static void main(String[] args) throws Exception {
        Path root = Paths.get(args[0]);
        Map<String, String[]> rows = new HashMap<>();
        for (String line : Files.readAllLines(root.resolve("resources.tsv"))) {
            String[] row = line.split("\\t");
            if (row.length < 3 || !row[1].matches("[A-Z2-7]{26}")) throw new AssertionError("Fixture");
            rows.put(row[0], row);
        }
        HomeResources.Source source = new HomeResources.Source() {
            public byte[] original(String name) throws Exception {
                if (!rows.containsKey(name)) throw new AssertionError("Missing sample " + name);
                return Files.readAllBytes(root.resolve(rows.get(name)[1]));
            }
            public long seed(String name) { return Long.parseLong(rows.get(name)[2]); }
            public byte[] key() throws Exception { return Files.readAllBytes(root.resolve("bundle.bin")); }
            public List<String> dependencies(String name) {
                String[] row = rows.get(name);
                return row == null ? Collections.emptyList() : Arrays.asList(Arrays.copyOfRange(row, 3, row.length));
            }
        };
        int checked = 0;
        try (ZipFile zip = new ZipFile(root.resolve("foil.zip").toFile());
             InputStream in = zip.getInputStream(zip.getEntry("atelier-android.json"))) {
            JSONObject manifest = new JSONObject(new String(readManifest(in), StandardCharsets.UTF_8));
            JSONArray resources = manifest.getJSONArray("resources");
            for (int i = 0; i < resources.length(); i++) {
                JSONObject row = resources.getJSONObject(i);
                if (!"foil".equals(row.getString("kind")) || !row.optString("mode").startsWith(FoilRecipe.PREFIX)) continue;
                String art = row.getString("art"), name = row.getString("name"), mode = row.getString("mode");
                String face = "Assets/_Wizard2Resources/Card/Textures/" + art;
                byte[] image = source.original(face);
                TextureBundle.crypt(image, source.key(), source.seed(face));
                TextureBundle texture = new TextureBundle(image, art);
                FoilRecipe recipe = new FoilRecipe(mode);
                for (String target : new String[]{name, name.replace("Materials/", "MaterialsLow/")}) {
                    if (!rows.containsKey(target)) {
                        if (target.equals(name)) throw new AssertionError("Missing target " + target);
                        continue;
                    }
                    byte[] result = MaterialResources.custom(source, target, texture, recipe);
                    TextureBundle.crypt(result, source.key(), source.seed(target));
                    if (!mode.equals(FoilRecipe.installed(new FoilPreview(result)))) throw new AssertionError(target);
                    Path tmp = Files.createTempFile(root, "material-", ".bundle");
                    try {
                        Files.write(tmp, result);
                        MaterialRuntimeProbe.main(new String[]{tmp.toString()});
                    } finally {
                        Files.deleteIfExists(tmp);
                    }
                    checked++;
                }
            }
        }
        if (checked == 0) throw new AssertionError("No custom foils tested");
        System.out.println("PASS desktop custom foil to Android, exact recipe round trip: " + checked);
    }

    private static byte[] readManifest(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int n; (n = in.read(chunk)) != -1; ) {
            if (out.size() + n > 8388608) throw new AssertionError("Fixture manifest too large");
            out.write(chunk, 0, n);
        }
        return out.toByteArray();
    }
}
