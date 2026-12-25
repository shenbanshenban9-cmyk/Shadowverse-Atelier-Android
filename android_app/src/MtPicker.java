package com.atelier.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;

/** MT's regular and TargetSdk28 builds share a package name within each channel. */
final class MtPicker {
    static final String STANDARD = "bin.mt.plus";
    static final String CLONE = "bin.mt.plus.canary";
    private static final String[] EDITIONS = { STANDARD, CLONE };

    private MtPicker() {}

    static List<String> installed(PackageManager pm) {
        List<String> found = new ArrayList<>();
        for (String pkg : EDITIONS) {
            try {
                if (pm.getApplicationInfo(pkg, 0).enabled) found.add(pkg);
            } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
                // The package may also be hidden by the current profile.
            }
        }
        return found;
    }

    static String title(String pkg) {
        return CLONE.equals(pkg) ? "MT 管理器（共存版）" : "MT 管理器（正式版）";
    }

    interface Starter {
        void start(Intent intent);
    }

    static boolean tryStart(Starter starter, Intent intent) {
        if (intent == null) return false;
        try {
            starter.start(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    static boolean openApp(Activity host, String pkg) {
        try {
            return tryStart(host::startActivity, host.getPackageManager().getLaunchIntentForPackage(pkg));
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    private static Intent file(String action, String mime, boolean openable) {
        Intent intent = new Intent(action).setType(mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (openable) intent.addCategory(Intent.CATEGORY_OPENABLE);
        return intent;
    }

    // Try directly: Android can allow starting a picker even if a package query was filtered.
    static boolean openMt(Starter starter, String pkg, String mime) {
        if (!STANDARD.equals(pkg) && !CLONE.equals(pkg)) return false;
        for (String type : "*/*".equals(mime) ? new String[]{mime} : new String[]{mime, "*/*"}) {
            for (boolean openable : new boolean[]{true, false}) {
                for (String action : new String[]{Intent.ACTION_GET_CONTENT, Intent.ACTION_OPEN_DOCUMENT}) {
                    if (tryStart(starter, file(action, type, openable).setPackage(pkg))) return true;
                }
            }
        }
        return false;
    }

    static boolean openSystem(Starter starter, String mime) {
        // Keep the platform chooser available to other file managers and renamed builds.
        Intent base = file(Intent.ACTION_GET_CONTENT, mime, true);
        return tryStart(starter, Intent.createChooser(base, "选择文件")) ||
               tryStart(starter, file(Intent.ACTION_OPEN_DOCUMENT, mime, true));
    }

    static Uri result(Intent data) {
        if (data == null) return null;
        if (data.getData() != null) return data.getData();
        ClipData clip = data.getClipData();
        if (clip == null || clip.getItemCount() != 1) return null;
        Uri uri = clip.getItemAt(0).getUri();
        return uri != null && "content".equals(uri.getScheme()) ? uri : null;
    }
}
