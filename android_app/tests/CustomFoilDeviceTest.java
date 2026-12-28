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
                    byte[] result = MaterialResources.custom(source, target, null, recipe);
                    TextureBundle.crypt(result, source.key(), source.seed(target));
                    FoilPreview unedited = new FoilPreview(result);
                    if (!mode.equals(FoilRecipe.installed(unedited))) throw new AssertionError(target);
                    verifyFace(source, target, texture, recipe, unedited);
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

    private static UnityTree.Value main(FoilPreview model) throws Exception {
        return model.slots.get("_MainTex").get("m_Texture");
    }

    private static void verifyFace(HomeResources.Source source, String target, TextureBundle art,
                                   FoilRecipe recipe, FoilPreview unedited) throws Exception {
        byte[] original = source.original(target);
        TextureBundle.crypt(original, source.key(), source.seed(target));
        FoilPreview base = new FoilPreview(original);
        UnityTree.Value before = main(base);
        if (!Arrays.equals(UnityTree.write(before), UnityTree.write(main(unedited))))
            throw new AssertionError(target + " changed a separate original illustration");

        byte[] pixels = new byte[art.width * art.height * 4];
        Arrays.fill(pixels, (byte) 97);
        TextureBundle changed = new TextureBundle(art.replace(pixels), "face");
        byte[] result = MaterialResources.custom(source, target, changed, recipe);
        TextureBundle.crypt(result, source.key(), source.seed(target));
        FoilPreview model = new FoilPreview(result);
        UnityTree.Value after = main(model);
        if (!recipe.mode().equals(FoilRecipe.installed(model))) throw new AssertionError("Lost recipe");
        int index = (int) before.get("m_FileID").number();
        SerializedAssets file = base.files.get(base.materialFile);
        if (index > 0) {
            String path = file.externals.get(index - 1);
            if (changed.pointsToFace(path.substring(path.lastIndexOf('/') + 1), before.get("m_PathID").number())) {
                if (!Arrays.equals(UnityTree.write(before), UnityTree.write(after)))
                    throw new AssertionError(target + " detached shared artwork");
                if (!MaterialResources.followsFace(model, changed))
                    throw new AssertionError(target + " missed a shared main texture");
                after.get("m_PathID").number(0);
                if (MaterialResources.followsFace(model, changed))
                    throw new AssertionError(target + " accepted an absent main texture");
                return;
            }
        }
        if (after.get("m_FileID").number() != 0) throw new AssertionError("Still using original " + target);
        SerializedAssets output = model.files.get(model.materialFile);
        long id = after.get("m_PathID").number();
        boolean found = false, loaded = false;
        for (SerializedAssets.Entry e : output.objects) {
            if (e.type == 28 && e.id == id)
                found = Arrays.equals(pixels, output.tree(e).get("image data").bytes);
            if (e.type == 142)
                for (UnityTree.Value ptr : output.tree(e).get("m_PreloadTable").array().children)
                    loaded |= ptr.get("m_FileID").number() == 0 && ptr.get("m_PathID").number() == id;
        }
        if (!found || !loaded) throw new AssertionError(target + " missing custom art or preload");
        for (SerializedAssets.Entry old : file.objects) if (old.type == 28 && old.id != id)
            for (SerializedAssets.Entry e : output.objects) if (e.id == old.id && !Arrays.equals(file.raw(old), output.raw(e)))
                throw new AssertionError(target + " edited another texture with the same name");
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
