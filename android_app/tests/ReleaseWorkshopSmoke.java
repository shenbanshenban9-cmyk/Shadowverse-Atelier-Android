package com.atelier.android;

import java.io.File;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;
import static com.atelier.android.WorkshopHttpTest.require;

/** Release-only checks using the version read by aapt and synthetic workshop items. */
public final class ReleaseWorkshopSmoke {
    static void update(String version) throws Exception {
        require(BuildInfo.VERSION.equals(version));
        require(BuildInfo.WORKSHOP_URL.startsWith("https://"));
        require(BuildInfo.WORKSHOP_TEST_CODE.isEmpty() && BuildInfo.WORKSHOP_CA.isEmpty());
        JSONObject apk = new JSONObject().put("state", "uploaded").put("size", 1)
                .put("name", "Shadowverse-Atelier-Android-v" + version + ".apk");
        JSONObject release = new JSONObject().put("tag_name", "v" + version)
                .put("assets", new JSONArray().put(apk));
        // Last public release and the original 1.3 cloud-test APK.
        for (String previous : new String[]{"1.2.3", "1.3.0"}) {
            AppUpdates.Release next = AppUpdates.parse(release, previous);
            require(next != null && next.version.equals(version));
        }
        require(AppUpdates.parse(release, version) == null);
        System.out.println("PASS release configuration and update offers from 1.2.3/1.3.0");
    }

    public static void main(String[] args) throws Exception {
        update(args[0]);
        File root = Files.createTempDirectory("workshop-").toFile();
        WorkshopPackageTest.checkDisplay();
        WorkshopPackageTest.checkInventory(root);
        WorkshopVoicesTest.check(root);
        WorkshopBundleTest.metadata();
        File zip = new File(root, "input.zip"), local = new File(root, "converted.zip");
        byte[] clip = "RIFF0000WAVE".getBytes("US-ASCII");
        for (String platform : new String[]{"pc", "android"}) {
            for (String from : new String[]{"global", "cn"}) {
                WorkshopBundleTest.build(zip, platform.equals("pc"), from, WorkshopUpdatesTest.PNG,
                        new byte[][]{clip, clip}, new JSONArray("[1,1,0,0,1,1,0,0,1,1,0,0]"));
                for (String to : new String[]{"global", "cn"}) {
                    WorkshopBundleTest.conversions(zip, local, platform, from, to);
                }
            }
        }
        System.out.println("PASS synthetic bundle metadata, eight conversion paths, individual imports and remainder");
        WorkshopHttpTest.checkLegacy(zip);
    }
}
