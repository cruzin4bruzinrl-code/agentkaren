package se.rob.agentkaren;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Tillgänglighetstjänsten som läser skärmen och trycker/skriver/sveper åt agenterna. */
public class AgentA11y extends AccessibilityService {
    static volatile AgentA11y inst;
    final Handler ui = new Handler(Looper.getMainLooper());
    final List<AccessibilityNodeInfo> last = new ArrayList<>();
    TextView pill;

    @Override protected void onServiceConnected() { inst = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { overlay(false); inst = null; super.onDestroy(); }

    synchronized String handle(String a, JSONObject o) throws Exception {
        switch (a) {
            case "read_screen": return readScreen();
            case "back": performGlobalAction(GLOBAL_ACTION_BACK); return after("Tryckte Tillbaka");
            case "home": performGlobalAction(GLOBAL_ACTION_HOME); return after("Gick till hemskärmen");
            case "recents": performGlobalAction(GLOBAL_ACTION_RECENTS); return after("Visar senaste appar");
            case "notifications": performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); return after("Öppnade notiser");
            case "tap": return tap(o);
            case "type": return type(o);
            case "swipe": return swipe(o.optString("dir", "up"));
            case "scroll": return scroll(o.optString("dir", "down"));
        }
        return "FEL: okänd action";
    }

    String after(String msg) throws InterruptedException {
        Thread.sleep(1300);
        return msg + "\n\nSKÄRMEN NU:\n" + readScreen();
    }

    synchronized String readScreen() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "App: okänd\n(kunde inte läsa skärmen – vänta en sekund och försök igen)";
        last.clear();
        StringBuilder sb = new StringBuilder("App: ").append(root.getPackageName()).append('\n');
        walk(root, sb, 0);
        if (last.isEmpty()) sb.append("(inga läsbara element)");
        String s = sb.toString();
        return s.length() > 6000 ? s.substring(0, 6000) + "\n…" : s;
    }

    void walk(AccessibilityNodeInfo n, StringBuilder sb, int depth) {
        if (n == null || depth > 40 || last.size() >= 160) return;
        if (n.isVisibleToUser()) {
            CharSequence t = n.getText(), d = n.getContentDescription();
            String txt = t != null && t.length() > 0 ? t.toString() : d != null ? d.toString() : "";
            if (n.isEditable() && n.getHintText() != null && txt.isEmpty()) txt = n.getHintText().toString();
            boolean act = n.isClickable() || n.isEditable() || n.isCheckable() || n.isScrollable();
            if (!txt.trim().isEmpty() || (act && n.isEditable())) {
                int idx = last.size();
                last.add(n);
                Rect r = new Rect(); n.getBoundsInScreen(r);
                String kind = n.isEditable() ? "fält" : n.isCheckable() ? (n.isChecked() ? "på" : "av") : n.isClickable() ? "knapp" : n.isScrollable() ? "lista" : "text";
                String tt = txt.replace('\n', ' ').trim();
                sb.append('[').append(idx).append("] ").append(tt.length() > 90 ? tt.substring(0, 90) : tt).append(" (").append(kind).append(")\n");
            }
        }
        for (int i = 0; i < n.getChildCount(); i++) walk(n.getChild(i), sb, depth + 1);
    }

    AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo c = n;
        for (int i = 0; i < 6 && c != null; i++) { if (c.isClickable()) return c; c = c.getParent(); }
        return null;
    }

    String tap(JSONObject o) throws Exception {
        AccessibilityNodeInfo n = null;
        if (o.has("index")) {
            int i = o.optInt("index", -1);
            if (i < 0 || i >= last.size()) return "FEL: index finns inte. Läs skärmen igen med read_screen.";
            n = last.get(i);
        } else if (o.has("text")) {
            String q = o.optString("text").toLowerCase(Locale.ROOT);
            readScreen();
            for (AccessibilityNodeInfo x : last) {
                CharSequence t = x.getText() != null ? x.getText() : x.getContentDescription();
                if (t != null && t.toString().toLowerCase(Locale.ROOT).contains(q)) { n = x; break; }
            }
            if (n == null) return "FEL: hittade inget med texten \"" + o.optString("text") + "\"\n\nSKÄRMEN NU:\n" + readScreen();
        } else if (o.has("x") && o.has("y")) {
            gesture(o.optInt("x"), o.optInt("y"), o.optInt("x"), o.optInt("y"), 60);
            return after("Tryckte på " + o.optInt("x") + "," + o.optInt("y"));
        }
        if (n == null) return "FEL: ange index, text eller x,y";
        String label = String.valueOf(n.getText() != null ? n.getText() : n.getContentDescription());
        AccessibilityNodeInfo c = clickable(n);
        boolean ok = c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        if (!ok) { Rect r = new Rect(); n.getBoundsInScreen(r); gesture(r.centerX(), r.centerY(), r.centerX(), r.centerY(), 60); }
        return after("Tryckte på \"" + label + "\"");
    }

    String type(JSONObject o) throws Exception {
        AccessibilityNodeInfo f = null;
        if (o.has("index")) {
            int i = o.optInt("index", -1);
            if (i >= 0 && i < last.size()) { f = last.get(i); f.performAction(AccessibilityNodeInfo.ACTION_CLICK); f.performAction(AccessibilityNodeInfo.ACTION_FOCUS); }
        }
        if (f == null || !f.isEditable()) {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root != null) f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        }
        if (f == null || !f.isEditable()) { for (AccessibilityNodeInfo x : last) if (x.isEditable()) { f = x; x.performAction(AccessibilityNodeInfo.ACTION_CLICK); break; } }
        if (f == null) return "FEL: hittade inget textfält. Tryck på fältet först.";
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, o.optString("text"));
        boolean ok = f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        if (o.optBoolean("enter", false)) { Thread.sleep(300); f.performAction(0x01000000 /* ACTION_IME_ENTER (API 30) */); }
        return after(ok ? "Skrev \"" + o.optString("text") + "\"" : "FEL: kunde inte skriva i fältet");
    }

    String swipe(String dir) throws Exception {
        DisplayMetrics m = getResources().getDisplayMetrics();
        int w = m.widthPixels, h = m.heightPixels, cx = w / 2, cy = h / 2;
        switch (dir) {
            case "up": gesture(cx, (int) (h * .75), cx, (int) (h * .3), 350); break;
            case "down": gesture(cx, (int) (h * .3), cx, (int) (h * .75), 350); break;
            case "left": gesture((int) (w * .85), cy, (int) (w * .15), cy, 300); break;
            default: gesture((int) (w * .15), cy, (int) (w * .85), cy, 300);
        }
        return after("Svepte " + dir);
    }

    String scroll(String dir) throws Exception {
        for (AccessibilityNodeInfo x : last) if (x.isScrollable()) {
            if (x.performAction(dir.equals("up") ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))
                return after("Scrollade " + dir);
        }
        return swipe(dir.equals("up") ? "down" : "up");
    }

    void gesture(int x1, int y1, int x2, int y2, long ms) throws InterruptedException {
        Path p = new Path(); p.moveTo(x1, y1); p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, ms)).build();
        CountDownLatch l = new CountDownLatch(1);
        ui.post(() -> dispatchGesture(g, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription d) { l.countDown(); }
            @Override public void onCancelled(GestureDescription d) { l.countDown(); }
        }, null));
        l.await(3, TimeUnit.SECONDS);
    }

    /** Liten pill högst upp som visar att agenterna arbetar – tryck för att stoppa. */
    void overlay(boolean show) {
        ui.post(() -> {
            WindowManager wm = getSystemService(WindowManager.class);
            if (!show) { if (pill != null) { try { wm.removeView(pill); } catch (Exception ignored) {} pill = null; } return; }
            if (pill != null) return;
            pill = new TextView(this);
            pill.setText("●  Agentkåren arbetar · tryck för att stoppa");
            pill.setTextColor(Color.WHITE);
            pill.setTextSize(13);
            int pad = (int) (12 * getResources().getDisplayMetrics().density);
            pill.setPadding(pad * 2, pad, pad * 2, pad);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.argb(235, 20, 24, 44)); bg.setCornerRadius(pad * 3); bg.setStroke(2, Color.rgb(126, 240, 193));
            pill.setBackground(bg);
            pill.setOnClickListener(v -> { MainActivity a = MainActivity.inst; if (a != null) a.runJs("window.__phoneStop&&window.__phoneStop()"); overlay(false); });
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL; lp.y = (int) (48 * getResources().getDisplayMetrics().density);
            try { wm.addView(pill, lp); } catch (Exception e) { pill = null; }
        });
    }
}
