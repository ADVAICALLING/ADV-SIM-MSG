package com.adv.superfastsms;

import android.Manifest;
import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.telephony.*;
import android.webkit.*;
import android.widget.Toast;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private WebView web;
    private SharedPreferences p;
    private volatile boolean running = false;
    private volatile boolean paused = false;
    private volatile int lic = -1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Object queueLock = new Object();

    private String deviceCode() {
        String id = Settings.Secure.getString(getContentResolver(), Settings.Secure.ANDROID_ID);
        int h = Math.abs((id == null ? "adv" : id).hashCode());
        return "ADV-" + String.format(Locale.US, "%06d", h % 1000000);
    }

    private String fetchUrl(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(12000); c.setReadTimeout(12000);
        c.setRequestProperty("Cache-Control", "no-cache");
        c.setRequestProperty("User-Agent", "ADV-SIM-MSG-Android");
        c.setRequestProperty("Accept", "application/vnd.github+json");
        try {
            int code = c.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            String body = out.toString("UTF-8");
            if (code < 200 || code >= 300) throw new IOException("GitHub HTTP " + code + ": " + body);
            return body;
        } finally { c.disconnect(); }
    }

    private void showNotice(String txt) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(new android.app.NotificationChannel("adv", "ADV SIM MSG", android.app.NotificationManager.IMPORTANCE_HIGH));
            android.app.Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new android.app.Notification.Builder(this, "adv") : new android.app.Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_dialog_email).setContentTitle("ADV SIM MSG")
                    .setContentText(txt).setStyle(new android.app.Notification.BigTextStyle().bigText(txt)).setAutoCancel(true);
            nm.notify(7, b.build());
        } catch (Exception ignored) { }
    }

    private void checkLicence() {
        if (Config.GIST_ID == null || Config.GIST_ID.trim().isEmpty()) { lic = 0; return; }
        new Thread(() -> {
            try {
                String api = fetchUrl("https://api.github.com/gists/" + Config.GIST_ID + "?t=" + System.currentTimeMillis());
                org.json.JSONObject root = new org.json.JSONObject(api);
                org.json.JSONObject files = root.optJSONObject("files");
                if (files == null || !files.has("licence.json")) throw new IOException("licence.json missing in Gist");
                String content = files.getJSONObject("licence.json").getString("content");
                org.json.JSONObject registry = new org.json.JSONObject(content);
                org.json.JSONArray arr = registry.optJSONArray("customers");
                int found = 0; String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
                String name = "", expiry = "";
                if (arr != null) for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject c = arr.getJSONObject(i);
                    if (c.optString("device").equalsIgnoreCase(deviceCode())) {
                        expiry = c.optString("expiry", ""); name = c.optString("name", "");
                        boolean expired = !expiry.isEmpty() && today.compareTo(expiry) > 0;
                        found = "ACTIVE".equalsIgnoreCase(c.optString("status")) && !expired ? 1 : 0;
                        break;
                    }
                }
                lic = found;
                p.edit().putInt("lic", found).putLong("licCheckedAt", System.currentTimeMillis())
                        .putString("licName", name).putString("licExpiry", expiry).apply();
                org.json.JSONObject nt = registry.optJSONObject("notice");
                if (nt != null) {
                    String nid = nt.optString("id"), txt = nt.optString("text");
                    if (!txt.isEmpty() && !nid.equals(p.getString("lastNotice", ""))) {
                        p.edit().putString("lastNotice", nid).apply(); showNotice(txt);
                        final String noticeText = txt, noticeId = nid;
                        runOnUiThread(() -> {
                            if (web != null) web.evaluateJavascript(
                                "if(window.showAdminNotice)window.showAdminNotice(" +
                                org.json.JSONObject.quote(noticeText) + "," +
                                org.json.JSONObject.quote(noticeId) + ")", null);
                        });
                    }
                }
            } catch (Exception e) {
                // A short offline grace avoids locking a paid customer out during a temporary outage.
                long age = System.currentTimeMillis() - p.getLong("licCheckedAt", 0L);
                lic = (p.getInt("lic", 0) == 1 && age <= 24L * 60L * 60L * 1000L) ? 1 : 0;
                p.edit().putString("lastError", e.getMessage() == null ? "Licence check failed" : e.getMessage()).apply();
            }
            runOnUiThread(() -> { if (web != null) web.evaluateJavascript("if(window.checkLic)checkLic()", null); });
        }).start();
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("adv", MODE_PRIVATE);
        web = new WebView(this);
        web.setWebChromeClient(new WebChromeClient());
        WebSettings ws = web.getSettings(); ws.setJavaScriptEnabled(true); ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true); ws.setAllowContentAccess(false);
        ws.setAllowFileAccessFromFileURLs(false); ws.setAllowUniversalAccessFromFileURLs(false);
        if (Build.VERSION.SDK_INT >= 26) ws.setSafeBrowsingEnabled(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception ignored) { }
                    return true;
                }
                return !"file".equalsIgnoreCase(u.getScheme());
            }
        });
        web.addJavascriptInterface(new Bridge(), "Android");
        setContentView(web);
        web.loadUrl("file:///android_asset/ui.html");
        requestNeededPermissions();
        checkLicence();
        handler.postDelayed(this::resumeSavedQueueIfAllowed, 4500);
        handler.postDelayed(new Runnable() { @Override public void run() { checkLicence(); resumeSavedQueueIfAllowed(); handler.postDelayed(this, 20000); } }, 20000);
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;
        ArrayList<String> need = new ArrayList<>();
        for (String x : new String[]{Manifest.permission.SEND_SMS, Manifest.permission.READ_CONTACTS,
                Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_PHONE_NUMBERS})
            if (checkSelfPermission(x) != PackageManager.PERMISSION_GRANTED) need.add(x);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), 1);
    }

    private void resumeSavedQueueIfAllowed() { if (lic == 1 && !rows("queue").isEmpty()) runQueue(); }
    private String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }
    private void resetDay() { if (!today().equals(p.getString("date", ""))) p.edit().putString("date", today()).putInt("sent0", 0).putInt("sent1", 0).apply(); }

    private List<String[]> rows(String key) {
        List<String[]> r = new ArrayList<>(); String s = p.getString(key, "");
        if (!s.isEmpty()) for (String line : s.split("\n")) { String[] a = line.split("\\|", -1); if (a.length >= 2) r.add(a); }
        return r;
    }
    private void saveRows(String key, List<String[]> r) {
        StringBuilder s = new StringBuilder();
        for (String[] a : r) { for (int i = 0; i < a.length; i++) { if (i > 0) s.append('|'); s.append(a[i].replace("\n", " ").replace("\r", " ")); } s.append('\n'); }
        p.edit().putString(key, s.toString()).apply();
    }

    private List<SubscriptionInfo> sims() {
        if (Build.VERSION.SDK_INT < 22) return new ArrayList<>();
        try {
            if (Build.VERSION.SDK_INT >= 22 && checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return new ArrayList<>();
            SubscriptionManager m = (SubscriptionManager) getSystemService(TELEPHONY_SUBSCRIPTION_SERVICE);
            List<SubscriptionInfo> l = m == null ? null : m.getActiveSubscriptionInfoList();
            return l == null ? new ArrayList<>() : l;
        } catch (Exception e) { return new ArrayList<>(); }
    }
    private SubscriptionInfo simForSlot(int slot) {
        for (SubscriptionInfo s : sims()) if (s.getSimSlotIndex() == slot) return s;
        return null;
    }

    private boolean sendOne(String phone, String msg, int slot) {
        if (slot < 0 || slot > 1) { p.edit().putString("lastError", "Invalid SIM slot").apply(); return false; }
        SubscriptionInfo info = simForSlot(slot);
        if (info == null) { p.edit().putString("lastError", "SIM " + (slot + 1) + " is not active").apply(); return false; }
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            p.edit().putString("lastError", "SMS permission not granted").apply(); return false;
        }
        String action = getPackageName() + ".SMS_SENT." + UUID.randomUUID();
        ArrayList<String> parts;
        try {
            SmsManager sms = Build.VERSION.SDK_INT >= 31 ? getSystemService(SmsManager.class).createForSubscriptionId(info.getSubscriptionId())
                    : SmsManager.getSmsManagerForSubscriptionId(info.getSubscriptionId());
            parts = sms.divideMessage(msg);
            if (parts == null || parts.isEmpty()) parts = new ArrayList<>(Collections.singletonList(msg));
            CountDownLatch latch = new CountDownLatch(parts.size()); AtomicBoolean failed = new AtomicBoolean(false);
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    if (getResultCode() != Activity.RESULT_OK) failed.set(true);
                    latch.countDown();
                }
            };
            IntentFilter filter = new IntentFilter(action);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED); else registerReceiver(receiver, filter);
            ArrayList<PendingIntent> sentIntents = new ArrayList<>();
            for (int i = 0; i < parts.size(); i++) {
                Intent sent = new Intent(action).setPackage(getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
                sentIntents.add(PendingIntent.getBroadcast(this, (int) (System.nanoTime() + i), sent, flags));
            }
            try {
                sms.sendMultipartTextMessage(phone, null, parts, sentIntents, null);
                boolean completed = latch.await(Math.max(60, parts.size() * 30L), TimeUnit.SECONDS);
                if (!completed) { p.edit().putString("lastError", "SMS sent confirmation timed out").apply(); return false; }
                if (failed.get()) p.edit().putString("lastError", "Network/operator rejected SMS").apply();
                return !failed.get();
            } finally { try { unregisterReceiver(receiver); } catch (Exception ignored) { } }
        } catch (SecurityException e) { p.edit().putString("lastError", "SMS permission / SIM access denied: " + e.getMessage()).apply(); return false; }
        catch (Exception e) { p.edit().putString("lastError", e.toString()).apply(); return false; }
    }

    private void runQueue() {
        synchronized (queueLock) { if (running) { paused = false; return; } running = true; }
        new Thread(() -> {
            int completedOk = 0, completedFail = 0, processed = 0;
            try {
                resetDay();
                while (true) {
                    if (lic != 1) break;
                    if (paused) { try { Thread.sleep(500); } catch (InterruptedException ignored) { } continue; }
                    List<String[]> q = rows("queue"); if (q.isEmpty()) break;
                    int l0 = Math.max(0, p.getInt("limit0", 100)), l1 = Math.max(0, p.getInt("limit1", 100));
                    int s0 = p.getInt("sent0", 0), s1 = p.getInt("sent1", 0), mode = p.getInt("mode", 2);
                    int sim = -1;
                    if (mode == 0 && s0 < l0 && simForSlot(0) != null) sim = 0;
                    else if (mode == 1 && s1 < l1 && simForSlot(1) != null) sim = 1;
                    else if (mode == 2) {
                        boolean a = s0 < l0 && simForSlot(0) != null, b = s1 < l1 && simForSlot(1) != null;
                        if (a && b) sim = s0 <= s1 ? 0 : 1; else if (a) sim = 0; else if (b) sim = 1;
                    }
                    if (sim < 0) break;
                    String[] job = q.get(0); boolean ok = sendOne(job[0], job[1], sim);
                    processed++;
                    if (ok) completedOk++; else completedFail++;
                    // Daily quota counts attempted sends, not only successful deliveries.
                    p.edit().putInt("sent" + sim, p.getInt("sent" + sim, 0) + 1).apply();
                    List<String[]> rep = rows("report");
                    rep.add(0, new String[]{job[0], ok ? "Safal" : "Fail", job[1], today(), "SIM " + (sim + 1), p.getString("lastError", "")});
                    if (rep.size() > 1000) rep = new ArrayList<>(rep.subList(0, 1000));
                    saveRows("report", rep);
                    // Remove only the job just attempted from the latest saved queue. This
                    // preserves jobs added while SMS sending was in progress and respects Stop.
                    List<String[]> latest = rows("queue");
                    for (int qi = 0; qi < latest.size(); qi++) {
                        if (latest.get(qi).length >= 2 && latest.get(qi)[0].equals(job[0]) && latest.get(qi)[1].equals(job[1])) { latest.remove(qi); break; }
                    }
                    saveRows("queue", latest);
                    try { Thread.sleep(Math.max(3, p.getInt("delay", 7)) * 1000L); } catch (InterruptedException ignored) { }
                }
            } finally {
                synchronized (queueLock) { running = false; }
                if (processed > 0 && !paused && rows("queue").isEmpty()) {
                    final int okCount = completedOk, failCount = completedFail;
                    runOnUiThread(() -> {
                        if (web != null) web.evaluateJavascript(
                            "if(window.onCampaignCompleted)window.onCampaignCompleted(" + okCount + "," + failCount + ")", null);
                    });
                }
            }
        }).start();
    }

    public class Bridge {
        @JavascriptInterface public String deviceCode2() { return deviceCode(); }
        @JavascriptInterface public int licStatus() { return lic; }
        @JavascriptInterface public String licInfo() {
            String exp = p.getString("licExpiry", ""), name = p.getString("licName", ""); long days = -1;
            try { Date e = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(exp); days = (e.getTime() - System.currentTimeMillis()) / 86400000L + 1; } catch (Exception ignored) { }
            org.json.JSONObject o = new org.json.JSONObject();
            try { o.put("status", lic); o.put("name", name); o.put("expiry", exp); o.put("days", days); o.put("gist", Config.GIST_ID.isEmpty() ? 0 : 1); o.put("lastError", p.getString("lastError", "")); return o.toString(); }
            catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public void recheck() { checkLicence(); }
        @JavascriptInterface public void setMode(int m) { if (m >= 0 && m <= 2) p.edit().putInt("mode", m).apply(); }
        @JavascriptInterface public String simList() {
            org.json.JSONArray a = new org.json.JSONArray();
            for (SubscriptionInfo s : sims()) {
                org.json.JSONObject o = new org.json.JSONObject();
                try { o.put("slot", s.getSimSlotIndex() + 1); o.put("name", String.valueOf(s.getDisplayName())); o.put("number", s.getNumber() == null ? "" : s.getNumber()); o.put("carrier", String.valueOf(s.getCarrierName())); o.put("subscriptionId", s.getSubscriptionId()); a.put(o); } catch (Exception ignored) { }
            }
            return a.toString();
        }
        @JavascriptInterface public String saveSettings(int a, int b, int d) {
            if (a < 0 || b < 0 || a > 10000 || b > 10000 || d < 3 || d > 3600) return "ERROR: Limit 0-10000 aur delay 3-3600 second rakhein";
            boolean ok = p.edit().putInt("limit0", a).putInt("limit1", b).putInt("delay", d).commit();
            return ok ? "OK" : "ERROR: Settings save nahi hui";
        }
        @JavascriptInterface public void saveTemplate(String t) { p.edit().putString("template", t).apply(); }
        @JavascriptInterface public String template() { return p.getString("template", ""); }
        @JavascriptInterface public String stats() {
            resetDay(); List<String[]> rep = rows("report"); int ok = 0, f = 0;
            for (String[] a : rep) if (a.length > 1 && a[1].equals("Safal")) ok++; else f++;
            int l0 = Math.max(0, p.getInt("limit0", 100)), l1 = Math.max(0, p.getInt("limit1", 100));
            int s0 = p.getInt("sent0", 0), s1 = p.getInt("sent1", 0), mode = p.getInt("mode", 2);
            boolean has0 = simForSlot(0) != null, has1 = simForSlot(1) != null; int active = (has0 ? 1 : 0) + (has1 ? 1 : 0);
            int totalLimit = mode == 0 ? (has0 ? l0 : 0) : mode == 1 ? (has1 ? l1 : 0) : (has0 ? l0 : 0) + (has1 ? l1 : 0);
            int totalSent = mode == 0 ? (has0 ? s0 : 0) : mode == 1 ? (has1 ? s1 : 0) : (has0 ? s0 : 0) + (has1 ? s1 : 0);
            int[] wk = new int[7]; String[] wl = new String[7]; String[] dn = {"Ravi", "Som", "Mang", "Budh", "Guru", "Shukra", "Shani"}; Calendar cal = Calendar.getInstance();
            for (int i = 6; i >= 0; i--) { Calendar c = (Calendar) cal.clone(); c.add(Calendar.DAY_OF_YEAR, i - 6); String ds = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(c.getTime()); wl[i] = i == 6 ? "Aaj" : dn[c.get(Calendar.DAY_OF_WEEK) - 1]; for (String[] x : rep) if (x.length > 3 && x[3].equals(ds)) wk[i]++; }
            org.json.JSONObject o = new org.json.JSONObject(); org.json.JSONArray wa = new org.json.JSONArray(), la = new org.json.JSONArray();
            for (int i = 0; i < 7; i++) { wa.put(wk[i]); la.put(wl[i]); }
            try { o.put("limit", totalLimit); o.put("sims", active); o.put("sent", totalSent); o.put("s1", s0); o.put("s2", s1); o.put("l1", l0); o.put("l2", l1); o.put("pending", rows("queue").size()); o.put("ok", ok); o.put("fail", f); o.put("delay", p.getInt("delay", 7)); o.put("mode", mode); o.put("week", wa); o.put("weekLabels", la); o.put("lastError", p.getString("lastError", "")); return o.toString(); } catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public String report() {
            List<String[]> rep = rows("report"); int ok = 0, f = 0; StringBuilder h = new StringBuilder();
            for (String[] a : rep) if (a.length > 1 && a[1].equals("Safal")) ok++; else f++;
            h.append("<b style='color:#159947'>Safal: ").append(ok).append("</b> &nbsp; <b style='color:#d33'>Fail: ").append(f).append("</b> &nbsp; <b style='color:#f08a00'>Pending: ").append(rows("queue").size()).append("</b><hr>");
            int c = 0; for (String[] a : rep) { if (c++ > 100) break; h.append("<div style='padding:8px 0;border-bottom:1px solid #eee'>").append(escapeHtml(a[0])).append(" <span style='float:right'><b>").append(escapeHtml(a[1])).append("</b></span><br><small>").append(a.length > 4 ? escapeHtml(a[4]) : "").append("</small></div>"); }
            if (rep.isEmpty()) h.append("<p style='color:#777'>Abhi koi SMS nahi gaya</p>"); return h.toString();
        }
        @JavascriptInterface public String start(String nums, String msg, int mode) {
            if (lic != 1) return "ERROR: Licence active nahi hai";
            if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) { runOnUiThread(() -> { Toast.makeText(MainActivity.this, "SMS permission Allow karo, fir Start dabao", Toast.LENGTH_LONG).show(); requestPermissions(new String[]{Manifest.permission.SEND_SMS}, 2); }); return "ERROR: SMS permission allow karein"; }
            if (mode < 0 || mode > 2) return "ERROR: SIM select karein";
            List<String[]> q = rows("queue"); HashSet<String> existing = new HashSet<>(); for (String[] x : q) existing.add(x[0] + "|" + x[1]);
            int added = 0; for (String n : nums.split(",")) { String number = n.trim().replaceAll("[^0-9]", ""); if (number.length() > 10) number = number.substring(number.length() - 10); if (number.matches("[6-9][0-9]{9}")) { String[] job = {number, msg.replace("|", " ")}; if (existing.add(number + "|" + job[1])) { q.add(job); added++; } } }
            if (added == 0) return "ERROR: Valid naye mobile number nahi mile";
            saveRows("queue", q); p.edit().putInt("mode", mode).apply(); paused = false; runQueue(); return "OK:" + added;
        }
        @JavascriptInterface public void startQueue() { paused = false; runQueue(); }
        @JavascriptInterface public void pauseQueue() { paused = true; }
        @JavascriptInterface public void resumeQueue() { paused = false; runQueue(); }
        @JavascriptInterface public void stopQueue() { paused = false; saveRows("queue", new ArrayList<>()); }
        @JavascriptInterface public void retryFail() { List<String[]> rep = rows("report"), q = rows("queue"), keep = new ArrayList<>(); for (String[] a : rep) if (a.length > 1 && a[1].equals("Fail")) q.add(new String[]{a[0], a.length > 2 ? a[2] : ""}); else keep.add(a); saveRows("report", keep); saveRows("queue", q); paused = false; runQueue(); }
        @JavascriptInterface public void pickContacts() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, 3); Toast.makeText(MainActivity.this, "Contacts permission allow karke dobara dabayein", Toast.LENGTH_LONG).show(); return; }
                LinkedHashSet<String> set = new LinkedHashSet<>();
                try { Cursor c = getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, new String[]{ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null); if (c != null) { while (c.moveToNext()) { String n = c.getString(0).replaceAll("[^0-9]", ""); if (n.length() > 10) n = n.substring(n.length() - 10); if (n.matches("[6-9][0-9]{9}")) set.add(n); } c.close(); } } catch (Exception ignored) { }
                Toast.makeText(MainActivity.this, set.size() + " contact mile", Toast.LENGTH_SHORT).show(); web.evaluateJavascript("addNumbers(" + org.json.JSONObject.quote(joinComma(set)) + ")", null);
            });
        }
        @JavascriptInterface public void pickFile() { runOnUiThread(() -> { Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT); i.setType("*/*"); i.addCategory(Intent.CATEGORY_OPENABLE); startActivityForResult(i, 7); }); }
    }

    private static String joinComma(Collection<String> values) { StringBuilder b = new StringBuilder(); for (String v : values) { if (b.length() > 0) b.append(','); b.append(v); } return b.toString(); }
    private static String escapeHtml(String s) { return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;"); }

    @Override public void onBackPressed() { if (Build.VERSION.SDK_INT >= 19 && web != null) web.evaluateJavascript("handleBack()", v -> { if (v == null || v.contains("false")) finish(); }); else super.onBackPressed(); }
    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data); if (res != RESULT_OK || data == null || data.getData() == null) return;
        if (req == 7) try (InputStream in = getContentResolver().openInputStream(data.getData()); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            LinkedHashSet<String> set = new LinkedHashSet<>(); java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?<!\\d)[6-9]\\d{9}(?!\\d)").matcher(out.toString("UTF-8")); while (m.find()) set.add(m.group());
            web.evaluateJavascript("addNumbers(" + org.json.JSONObject.quote(joinComma(set)) + ")", null); Toast.makeText(this, set.size() + " number mile", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { Toast.makeText(this, "File read nahi hui: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }
}
