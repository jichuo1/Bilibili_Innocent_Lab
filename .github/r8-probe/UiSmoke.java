package r8audit.api30;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicBoolean;

public final class UiSmoke {
    private final Instrumentation instrument=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation();
    @org.junit.Test public void roundTrip() throws Throwable {
        String variant=androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("variant");
        Activity main = null, groups = null;
        try {
            check(Build.VERSION.SDK_INT == 30, "API " + Build.VERSION.SDK_INT);
            Context ctx = instrument.getTargetContext();
            if ("debug".equals(variant)) {
                String pkg = ctx.getPackageName() + ".settings.terms.";
                ClassLoader loader = ctx.getClassLoader();
                Class<?> store = loader.loadClass(pkg + "UserTermsConsentStore");
                Class<? extends Enum> decision = loader.loadClass(pkg + "UserTermsDecision").asSubclass(Enum.class);
                Object accepted = Enum.valueOf(decision, "ACCEPTED");
                Object ok = store.getMethod("writeDecision", Context.class, decision).invoke(
                    store.getField("INSTANCE").get(null), ctx, accepted);
                check(Boolean.TRUE.equals(ok), "seed consent");
            }
            main = launch(ctx, "MainActivity");
            waitFocus(main);
            groups = launch(ctx, "PluginGroupManagementActivity");
            waitFocus(groups);
            final Activity screen = groups;
            for (int cycle=0; cycle<2; cycle++) {
                AtomicBoolean clicked = new AtomicBoolean();
                await(() -> { instrument.runOnMainSync(() -> {
                    View button = findButton(screen.getWindow().getDecorView());
                    if (button != null) clicked.set(button.performClick());
                }); return clicked.get(); }, "new group button");
                await(() -> { AccessibilityNodeInfo root=instrument.getUiAutomation().getRootInActiveWindow();
                    return root != null && hasField(root); }, "dialog field");
                instrument.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                waitFocus(screen);
                await(() -> { AccessibilityNodeInfo root=instrument.getUiAutomation().getRootInActiveWindow();
                    return root != null && !hasField(root); }, "closed dialog");
                check(!screen.isFinishing() && !screen.isDestroyed(), "group screen survived Back");
            }
            Bundle report=new Bundle();
            report.putString("ui", variant + " sdk30 main_and_group_modal_twice");
            instrument.sendStatus(0,report);
        } finally {
            final Activity first=main, second=groups;
            instrument.runOnMainSync(() -> {
                if (second!=null) second.finish();
                if (first!=null) first.finish();
            });
        }
    }

    private Activity launch(Context c,String name) {
        Intent i = new Intent().setClassName(c.getPackageName(), c.getPackageName()+".ui.activity."+name)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return instrument.startActivitySync(i);
    }
    private void waitFocus(Activity a) {
        await(() -> { AtomicBoolean focus=new AtomicBoolean();
            instrument.runOnMainSync(() -> focus.set(a.hasWindowFocus() && !a.isFinishing()));
            return focus.get(); }, "activity focus " + a.getComponentName());
    }
    private static View findButton(View v) {
        if (v instanceof TextView && v.isClickable() && v.isShown() && v.isEnabled() &&
                "New group".equalsIgnoreCase(((TextView)v).getText().toString())) return v;
        if (v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for (int i=0;i<group.getChildCount();i++) { View r=findButton(group.getChildAt(i)); if(r!=null)return r; }
        }
        return null;
    }
    private static boolean hasField(AccessibilityNodeInfo node) {
        if ("Group name".contentEquals(node.getContentDescription()==null?"":node.getContentDescription())) return true;
        for (int i=0;i<node.getChildCount();i++) {
            AccessibilityNodeInfo child=node.getChild(i); if (child==null) continue;
            boolean hit=hasField(child); child.recycle(); if(hit)return true;
        }
        return false;
    }
    interface Probe { boolean ok(); }
    private static void await(Probe f,String desc) {
        long end=SystemClock.uptimeMillis()+15000;
        do { if(f.ok())return; SystemClock.sleep(120); } while(SystemClock.uptimeMillis()<end);
        throw new AssertionError(desc);
    }
    private static void check(boolean pass,String detail){if(!pass)throw new AssertionError(detail);}
}
