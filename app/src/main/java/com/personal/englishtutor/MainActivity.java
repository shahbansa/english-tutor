package com.personal.englishtutor;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.speech.*;
import android.speech.tts.TextToSpeech;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;

public class MainActivity extends Activity {
    private static final String[] MODELS = {"gemini-flash-latest", "gemini-flash-lite-latest", "gemini-2.5-flash", "gemini-2.5-flash-lite"};
    private WebView web;
    private TextToSpeech tts;
    private SpeechRecognizer rec;
    private boolean ttsReady = false;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
        tts = new TextToSpeech(this, st -> { if (st == TextToSpeech.SUCCESS) { tts.setLanguage(Locale.US); ttsReady = true; } });
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest r) { ui.post(() -> r.grant(r.getResources())); }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    private void js(String code) { ui.post(() -> web.evaluateJavascript(code, null)); }

    class Bridge {
        SharedPreferences sp() { return getSharedPreferences("p", MODE_PRIVATE); }
        @JavascriptInterface public String getKey() { return sp().getString("k", ""); }
        @JavascriptInterface public void setKey(String k) { sp().edit().putString("k", k.trim()).apply(); }

        @JavascriptInterface public void speak(String text) {
            if (!ttsReady) { js("onSpeakEnd()"); return; }
            tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                public void onStart(String id) { js("onSpeakStart()"); }
                public void onDone(String id) { js("onSpeakEnd()"); }
                public void onError(String id) { js("onSpeakEnd()"); }
            });
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u");
        }
        @JavascriptInterface public void stopSpeak() { tts.stop(); }

        @JavascriptInterface public void listen() {
            ui.post(() -> {
                if (rec != null) rec.destroy();
                rec = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                rec.setRecognitionListener(new RecognitionListener() {
                    public void onResults(Bundle r) {
                        ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        js("onHeard(" + JSONObject.quote(l == null || l.isEmpty() ? "" : l.get(0)) + ")");
                    }
                    public void onError(int e) { js("onHeard('')"); }
                    public void onReadyForSpeech(Bundle p) { js("onListening()"); }
                    public void onBeginningOfSpeech() {} public void onRmsChanged(float v) {}
                    public void onBufferReceived(byte[] b) {} public void onEndOfSpeech() {}
                    public void onPartialResults(Bundle p) {} public void onEvent(int t, Bundle p) {}
                });
                Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US");
                rec.startListening(i);
            });
        }

        @JavascriptInterface public void ask(String system, String messagesJson) {
            final String key = getKey();
            new Thread(() -> {
                try {
                    JSONArray in0 = new JSONArray(messagesJson), contents = new JSONArray();
                    for (int i = 0; i < in0.length(); i++) {
                        JSONObject m = in0.getJSONObject(i);
                        contents.put(new JSONObject()
                            .put("role", m.getString("role").equals("assistant") ? "model" : "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", m.getString("content")))));
                    }
                    JSONObject body = new JSONObject();
                    body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))));
                    body.put("contents", contents);
                    body.put("generationConfig", new JSONObject().put("maxOutputTokens", 400));
                    int code = 0; StringBuilder sb = new StringBuilder();
                    outer:
                    for (int attempt = 0; attempt < 2; attempt++) {
                        for (String model : MODELS) {
                            HttpURLConnection c = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
                            c.setRequestMethod("POST");
                            c.setConnectTimeout(15000); c.setReadTimeout(60000);
                            c.setRequestProperty("content-type", "application/json");
                            c.setRequestProperty("x-goog-api-key", key);
                            c.setDoOutput(true);
                            try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); }
                            code = c.getResponseCode();
                            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
                            sb = new StringBuilder();
                            try (BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"))) {
                                String ln; while ((ln = r.readLine()) != null) sb.append(ln);
                            }
                            if (code < 400) break outer;
                            if (code == 400 || code == 401 || code == 403) break outer; // bad key/request: don't retry
                        }
                        Thread.sleep(2500);
                    }
                    if (code >= 400) { js("onError(" + JSONObject.quote("API " + code + ": " + sb) + ")"); return; }
                    String text = new JSONObject(sb.toString()).getJSONArray("candidates").getJSONObject(0)
                        .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text");
                    js("onReply(" + JSONObject.quote(text) + ")");
                } catch (Exception e) { js("onError(" + JSONObject.quote(String.valueOf(e)) + ")"); }
            }).start();
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (rec != null) rec.destroy();
        if (tts != null) tts.shutdown();
    }
}
