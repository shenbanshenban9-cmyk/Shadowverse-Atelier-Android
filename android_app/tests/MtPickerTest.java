package com.atelier.android;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** ART regression test. The starter here never launches a third-party app. */
public final class MtPickerTest {
    private static void check(boolean condition) {
        if (!condition) throw new AssertionError();
    }

    public static void main(String[] args) {
        for(String pkg : new String[]{MtPicker.STANDARD,MtPicker.CLONE}){
            for(String mime : new String[]{"*/*","application/zip","image/*"}){
                List<Intent> attempts=new ArrayList<>();
                check(MtPicker.openMt(attempts::add,pkg,mime));
                check(attempts.size()==1);
                Intent i=attempts.get(0);
                check(pkg.equals(i.getPackage())&&mime.equals(i.getType()));
                check(Intent.ACTION_GET_CONTENT.equals(i.getAction())&&i.hasCategory(Intent.CATEGORY_OPENABLE));
                check(i.getFlags()==Intent.FLAG_GRANT_READ_URI_PERMISSION);
                check(MtPicker.openMt(intent->{
                    if(!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction()))throw new ActivityNotFoundException();
                },pkg,mime));
                check(MtPicker.openMt(intent->{
                    if(intent.hasCategory(Intent.CATEGORY_OPENABLE)||!"*/*".equals(intent.getType()))
                        throw new ActivityNotFoundException();
                },pkg,mime));
                check(!MtPicker.openMt(intent->{throw new SecurityException();},pkg,mime));
                check(!MtPicker.openMt(intent->{throw new ActivityNotFoundException();},pkg,mime));
                attempts.clear();
                check(MtPicker.openSystem(attempts::add,mime));
                check(attempts.size()==1&&Intent.ACTION_CHOOSER.equals(attempts.get(0).getAction()));
                Intent chosen=attempts.get(0).getParcelableExtra(Intent.EXTRA_INTENT);
                check(chosen.getPackage()==null&&chosen.getType().equals(mime));
                check(MtPicker.openSystem(intent->{
                    if(Intent.ACTION_CHOOSER.equals(intent.getAction()))throw new ActivityNotFoundException();
                    check(Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction()));
                },mime));
            }
        }
        check(!MtPicker.openMt(intent->{throw new AssertionError();},"example.unknown","image/*"));
        Uri uri=Uri.parse("content://example.test/mod.zip");
        Intent result=new Intent();
        check(MtPicker.result(null)==null&&MtPicker.result(result)==null);
        ClipData clip=ClipData.newRawUri("test",uri);
        result.setClipData(clip);
        check(uri.equals(MtPicker.result(result)));
        clip.addItem(new ClipData.Item(uri));
        check(MtPicker.result(result)==null);
        check(uri.equals(MtPicker.result(result.setData(uri))));
        System.out.println("PASS MT standard, coexist, legacy, blocked, chooser, MIME and single-file returns");
    }
}
