package com.atelier.android;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.PathInterpolator;

/** Only animate a new destination, never a data refresh within the same screen. */
final class PageMotion {
    private String page;
    int enter(String next){
        String from=page;page=next;
        if(from==null||next.equals(from))return 0;
        if("home".equals(next)||"settings".equals(from))return -1;
        if("mods".equals(next)&&!"home".equals(from))return -1;
        if("cards".equals(next)&&"detail".equals(from))return -1;
        return 1;
    }
    static void reset(View view){
        view.animate().cancel();
        view.setTranslationX(0f);
        view.setAlpha(1f);
    }
    static void reveal(View view,int direction){
        reset(view);
        if(direction==0||!ValueAnimator.areAnimatorsEnabled()||!view.isShown())return;
        float density=view.getResources().getDisplayMetrics().density;
        view.setTranslationX((direction>0?28f:-17f)*density);
        view.setAlpha(direction>0?.76f:.87f);
        view.animate().translationX(0f).alpha(1f)
            .setInterpolator(new PathInterpolator(.22f,1f,.36f,1f))
            .setDuration(direction>0?300:250).start();
    }
}
