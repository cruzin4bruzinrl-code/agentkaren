package se.rob.agentkaren;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.telephony.SmsManager;
import android.view.KeyEvent;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** JavaScript-bryggan: window.Phone.exec(id, action, json) -> window.__phoneCb(id, resultat). */
public class PhoneBridge {
    final MainActivity act;
    final WebView web;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService ex = Executors.newSingleThreadExecutor();
    TextToSpeech tts;
    volatile boolean ttsReady = false;

    PhoneBridge(MainActivity a, WebView w) {
        act = a; web = w;
        tts = new TextToSpeech(a, st -> {
            if (st == TextToSpeech.SUCCESS) { tts.setLanguage(new Locale("sv", "SE")); ttsReady = true; }
        });
    }

    void shutdown() { try { tts.shutdown(); } catch (Exception ignored) {} ex.shutdownNow(); }

    @JavascriptInterface public String version() { return "1"; }
    @JavascriptInterface public boolean a11y() { return AgentA11y.inst != null; }

    @JavascriptInterface
    public void exec(String id, String action, String json) {
        ex.submit(() -> {
            String r;
            try { r = run(action, new JSONObject(json == null || json.isEmpty() ? "{}" : json)); }
            catch (Throwable e) { r = "FEL: " + e.getMessage(); }
            act.runJs("window.__phoneCb&&window.__phoneCb(" + JSONObject.quote(id) + "," + JSONObject.quote(r == null ? "" : r) + ")");
        });
    }

    String run(String a, JSONObject o) throws Exception {
        switch (a) {
            case "open_app": return openApp(o.optString("name"));
            case "list_apps": return listApps();
            case "alarm": {
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM)
                        .putExtra(AlarmClock.EXTRA_HOUR, o.optInt("hour", 7))
                        .putExtra(AlarmClock.EXTRA_MINUTES, o.optInt("minute", 0))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, o.optString("label", "Agentkåren"))
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(i);
                return String.format(Locale.ROOT, "Larm ställt %02d:%02d", o.optInt("hour", 7), o.optInt("minute", 0));
            }
            case "timer": {
                Intent i = new Intent(AlarmClock.ACTION_SET_TIMER)
                        .putExtra(AlarmClock.EXTRA_LENGTH, o.optInt("seconds", 60))
                        .putExtra(AlarmClock.EXTRA_MESSAGE, o.optString("label", "Agentkåren"))
                        .putExtra(AlarmClock.EXTRA_SKIP_UI, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(i);
                return "Timer startad på " + o.optInt("seconds", 60) + " sekunder";
            }
            case "call": {
                String n = o.optString("number").replaceAll("[^0-9+]", "");
                if (n.isEmpty()) return "FEL: number saknas";
                boolean can = act.checkSelfPermission(Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED;
                if (!can) ui.post(() -> act.requestPermissions(new String[]{Manifest.permission.CALL_PHONE}, 2));
                act.startActivity(new Intent(can ? Intent.ACTION_CALL : Intent.ACTION_DIAL, Uri.parse("tel:" + n)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return can ? "Ringer " + n : "Öppnade telefonen med " + n + " (användaren trycker Ring)";
            }
            case "sms": {
                String n = o.optString("number").replaceAll("[^0-9+]", ""), t = o.optString("text");
                if (n.isEmpty()) return "FEL: number saknas";
                if (act.checkSelfPermission(Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED) {
                    SmsManager sm = act.getSystemService(SmsManager.class);
                    sm.sendMultipartTextMessage(n, null, sm.divideMessage(t), null, null);
                    return "Sms skickat till " + n;
                }
                ui.post(() -> act.requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 3));
                act.startActivity(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + n)).putExtra("sms_body", t).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Öppnade sms med färdig text till " + n + " (användaren trycker Skicka)";
            }
            case "flashlight": {
                CameraManager cm = act.getSystemService(CameraManager.class);
                for (String cid : cm.getCameraIdList()) {
                    Boolean f = cm.getCameraCharacteristics(cid).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    if (f != null && f) { cm.setTorchMode(cid, o.optBoolean("on", true)); return o.optBoolean("on", true) ? "Ficklampan är tänd" : "Ficklampan är släckt"; }
                }
                return "FEL: ingen ficklampa hittades";
            }
            case "media": {
                AudioManager am = act.getSystemService(AudioManager.class);
                String c = o.optString("cmd", "play");
                int k = c.equals("next") ? KeyEvent.KEYCODE_MEDIA_NEXT : c.equals("prev") ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        : c.equals("pause") ? KeyEvent.KEYCODE_MEDIA_PAUSE : c.equals("play") ? KeyEvent.KEYCODE_MEDIA_PLAY : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, k));
                am.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, k));
                return "Media: " + c;
            }
            case "volume": {
                AudioManager am = act.getSystemService(AudioManager.class);
                int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int lv = Math.max(0, Math.min(100, o.optInt("level", 50)));
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(lv * max / 100f), AudioManager.FLAG_SHOW_UI);
                return "Volym " + lv + " %";
            }
            case "open_url": {
                act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(o.optString("url"))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Öppnade " + o.optString("url");
            }
            case "navigate": {
                String to = Uri.encode(o.optString("to"));
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + to)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try { act.startActivity(i); } catch (ActivityNotFoundException e) {
                    act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + to)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
                return "Vägbeskrivning startad till " + o.optString("to");
            }
            case "battery": {
                BatteryManager bm = act.getSystemService(BatteryManager.class);
                return "Batteri " + bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) + " %" + (bm.isCharging() ? ", laddar" : "");
            }
            case "speak": return speak(o);
            case "listen": return listen();
            case "copy": {
                CountDownLatch l = new CountDownLatch(1);
                ui.post(() -> { act.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Agentkåren", o.optString("text"))); l.countDown(); });
                l.await(2, TimeUnit.SECONDS);
                return "Kopierat";
            }
            case "share": {
                Intent s = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, o.optString("text"));
                act.startActivity(Intent.createChooser(s, "Dela").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Delning öppnad";
            }
            case "save": return save(o.optString("name", "agentkaren.txt"), o.optString("content"));
            case "front": {
                act.startActivity(new Intent(act, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_NEW_TASK));
                return "ok";
            }
            case "a11y_settings": {
                act.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return "Öppnade Tillgänglighet";
            }
            case "overlay": {
                AgentA11y s = AgentA11y.inst;
                if (s != null) s.overlay(o.optBoolean("show", false));
                return "ok";
            }
            case "read_screen": case "tap": case "type": case "swipe": case "scroll": case "back": case "home": case "recents": case "notifications": {
                AgentA11y s = AgentA11y.inst;
                if (s == null) return "FEL: Telefonstyrning är inte påslagen. Be användaren öppna Inställningar → Tillgänglighet → Installerade appar → Agentkåren och slå på den (action a11y_settings öppnar sidan).";
                return s.handle(a, o);
            }
        }
        return "FEL: okänd action " + a;
    }

    static String norm(String s) {
        return Normalizer.normalize(s == null ? "" : s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}", "").replaceAll("[^a-z0-9]", "");
    }

    List<ResolveInfo> launchers() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        return act.getPackageManager().queryIntentActivities(i, 0);
    }

    String listApps() {
        PackageManager pm = act.getPackageManager();
        List<String> out = new ArrayList<>();
        for (ResolveInfo r : launchers()) out.add(r.loadLabel(pm).toString());
        java.util.Collections.sort(out, String.CASE_INSENSITIVE_ORDER);
        return out.size() + " appar: " + String.join(", ", out);
    }

    String openApp(String name) throws InterruptedException {
        if (name == null || name.isEmpty()) return "FEL: name saknas";
        PackageManager pm = act.getPackageManager();
        String q = norm(name);
        ResolveInfo best = null; int bestScore = 0;
        for (ResolveInfo r : launchers()) {
            String l = norm(r.loadLabel(pm).toString()), p = r.activityInfo.packageName.toLowerCase(Locale.ROOT);
            int sc = l.equals(q) ? 100 : l.startsWith(q) ? 80 : l.contains(q) ? 60 : p.contains(q) ? 40 : (q.contains(l) && l.length() > 2) ? 30 : 0;
            if (sc > bestScore) { bestScore = sc; best = r; }
        }
        if (best == null) return "FEL: hittade ingen app som heter \"" + name + "\". Använd list_apps.";
        Intent i = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (i == null) return "FEL: appen kan inte öppnas";
        act.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        String label = best.loadLabel(pm).toString();
        Thread.sleep(2200);
        AgentA11y s = AgentA11y.inst;
        return "Öppnade " + label + (s != null ? "\n\nSKÄRMEN NU:\n" + s.readScreen() : "");
    }

    String speak(JSONObject o) throws InterruptedException {
        if (o.optBoolean("stop")) { tts.stop(); return "ok"; }
        for (int i = 0; i < 30 && !ttsReady; i++) Thread.sleep(100);
        if (!ttsReady) return "FEL: uppläsning saknas";
        CountDownLatch done = new CountDownLatch(1);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            public void onStart(String u) {}
            public void onDone(String u) { done.countDown(); }
            public void onError(String u) { done.countDown(); }
            public void onStop(String u, boolean i) { done.countDown(); }
        });
        tts.speak(o.optString("text"), TextToSpeech.QUEUE_FLUSH, null, "ak");
        done.await(120, TimeUnit.SECONDS);
        return "ok";
    }

    String listen() throws InterruptedException {
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ui.post(() -> act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1));
            return "FEL: Tillåt mikrofonen och försök igen";
        }
        if (!SpeechRecognizer.isRecognitionAvailable(act)) return "FEL: taligenkänning saknas på telefonen";
        final String[] res = {""};
        CountDownLatch l = new CountDownLatch(1);
        final SpeechRecognizer[] holder = new SpeechRecognizer[1];
        ui.post(() -> {
            SpeechRecognizer sr = SpeechRecognizer.createSpeechRecognizer(act);
            holder[0] = sr;
            sr.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) {}
                public void onBeginningOfSpeech() {}
                public void onRmsChanged(float v) {}
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {}
                public void onError(int e) { l.countDown(); }
                public void onResults(Bundle r) {
                    ArrayList<String> m = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (m != null && !m.isEmpty()) res[0] = m.get(0);
                    l.countDown();
                }
                public void onPartialResults(Bundle p) {}
                public void onEvent(int t, Bundle p) {}
            });
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "sv-SE");
            sr.startListening(i);
        });
        l.await(15, TimeUnit.SECONDS);
        ui.post(() -> { if (holder[0] != null) holder[0].destroy(); });
        return res[0];
    }

    String save(String name, String content) throws Exception {
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        Uri u = act.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (u == null) return "FEL: kunde inte spara";
        try (OutputStream os = act.getContentResolver().openOutputStream(u)) { os.write(content.getBytes(StandardCharsets.UTF_8)); }
        return "Sparad i Hämtade filer: " + name;
    }
}
