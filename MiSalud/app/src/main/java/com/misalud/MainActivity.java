package com.misalud;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.Arrays;
import org.json.JSONArray;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import org.json.JSONObject;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationManager;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;

public class MainActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xFFD95D08);
        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Android");
        // OpenStreetMap exige que la app se identifique al pedir el mapa
        s.setUserAgentString(s.getUserAgentString() + " MiSalud/2.0 (com.misalud)");
        web.loadDataWithBaseURL("https://appassets.androidplatform.net/", page(), "text/html", "UTF-8", null);
        setContentView(web);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        Reminder.schedule(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.evaluateJavascript("window.refreshHealth && refreshHealth()", null);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code != 3 || Build.VERSION.SDK_INT < 34) return;
        if (Health.granted(this)) {
            web.evaluateJavascript("refreshHealth()", null);
        } else {
            // Si Android ya no muestra la pregunta, se dan desde Health Connect
            if (!Health.openSettings(this)) {
                Toast.makeText(this, "Abre Health Connect (Ajustes > Seguridad y privacidad), toca Mi Salud y activa Permitir todo.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private String page() {
        try (InputStream in = getAssets().open("index.html")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean located() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private static final int REQ_CAMERA = 10, REQ_GALLERY = 11;

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        Uri uri = null;
        if (result == RESULT_OK) {
            if (request == REQ_CAMERA) uri = Uri.parse("content://com.misalud.photo/foto.jpg");
            else if (request == REQ_GALLERY && data != null) uri = data.getData();
        }
        if (uri == null) {
            web.evaluateJavascript("onPhoto('')", null);
            return;
        }
        final Uri photo = uri;
        new Thread(() -> sendPhoto(photo)).start();
    }

    /** Reduce la foto a ~1000 px, la endereza y la entrega a la página en base64. */
    private void sendPhoto(Uri uri) {
        String b64 = "";
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, o);
            }
            int sample = 1;
            while (Math.max(o.outWidth, o.outHeight) / sample > 2000) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                bmp = BitmapFactory.decodeStream(in, null, o);
            }
            if (bmp != null) {
                int turn = 0;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    int orientation = new ExifInterface(in).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                    if (orientation == ExifInterface.ORIENTATION_ROTATE_90) turn = 90;
                    else if (orientation == ExifInterface.ORIENTATION_ROTATE_180) turn = 180;
                    else if (orientation == ExifInterface.ORIENTATION_ROTATE_270) turn = 270;
                } catch (IOException e) {
                    Log.w("MiSalud", "Sin datos EXIF", e);
                }
                float scale = Math.min(1f, 1024f / Math.max(bmp.getWidth(), bmp.getHeight()));
                Matrix m = new Matrix();
                m.postScale(scale, scale);
                m.postRotate(turn);
                Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                out.compress(Bitmap.CompressFormat.JPEG, 82, bytes);
                b64 = Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP);
            }
        } catch (Exception e) {
            Log.w("MiSalud", "No se pudo leer la foto", e);
        }
        final String result = b64;
        runOnUiThread(() -> web.evaluateJavascript("onPhoto('" + result + "')", null));
    }

    private void reply(String id, int status, String text) {
        runOnUiThread(() -> web.evaluateJavascript("onHttp(" + JSONObject.quote(id) + "," + status
                + "," + JSONObject.quote(text) + ")", null));
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        in.close();
        return out.toString("UTF-8");
    }

    private class Bridge {
        @JavascriptInterface
        public void takePhoto() {
            runOnUiThread(() -> {
                Uri uri = Uri.parse("content://com.misalud.photo/foto.jpg");
                Intent camera = new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                camera.setClipData(ClipData.newRawUri("foto", uri));
                try {
                    startActivityForResult(camera, REQ_CAMERA);
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(MainActivity.this, "No encontré una app de cámara", Toast.LENGTH_LONG).show();
                    web.evaluateJavascript("onPhoto('')", null);
                }
            });
        }

        @JavascriptInterface
        public void pickPhoto() {
            runOnUiThread(() -> {
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT)
                        .setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
                startActivityForResult(Intent.createChooser(pick, "Elegir foto"), REQ_GALLERY);
            });
        }

        private File fotosDir() {
            File d = new File(getFilesDir(), "fotos");
            if (!d.exists()) d.mkdirs();
            return d;
        }

        private boolean okName(String n) {
            return n != null && n.matches("^\\d{4}-\\d{2}-\\d{2}_(frente|lado|espalda)\\.jpg$");
        }

        @JavascriptInterface
        public void savePhoto(String name, String b64) {
            if (!okName(name)) return;
            try (FileOutputStream o = new FileOutputStream(new File(fotosDir(), name))) {
                o.write(Base64.decode(b64, Base64.DEFAULT));
            } catch (Exception e) {
                Log.w("MiSalud", "No se pudo guardar la foto", e);
            }
        }

        @JavascriptInterface
        public String listPhotos() {
            JSONArray arr = new JSONArray();
            String[] names = fotosDir().list();
            if (names != null) {
                Arrays.sort(names);
                for (String s : names) if (okName(s)) arr.put(s);
            }
            return arr.toString();
        }

        @JavascriptInterface
        public String getPhoto(String name) {
            if (!okName(name)) return "";
            File f = new File(fotosDir(), name);
            if (!f.exists()) return "";
            try (FileInputStream in = new FileInputStream(f)) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                return "data:image/jpeg;base64," + Base64.encodeToString(b.toByteArray(), Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        @JavascriptInterface
        public void deletePhoto(String name) {
            if (okName(name)) new File(fotosDir(), name).delete();
        }

        @JavascriptInterface
        public void openUrl(String url) {
            if (url.equals("https://aistudio.google.com/apikey")
                    || url.equals("https://fdc.nal.usda.gov/api-key-signup")) {
                runOnUiThread(() -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))));
            }
        }

        /** Las consultas a internet las hace el teléfono; solo se permiten Gemini y USDA. */
        @JavascriptInterface
        public void http(String id, String method, String url, String headers, String body) {
            if (!url.startsWith("https://generativelanguage.googleapis.com/")
                    && !url.startsWith("https://api.nal.usda.gov/")) {
                reply(id, -2, "URL no permitida");
                return;
            }
            new Thread(() -> {
                int status = -1;
                String text;
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(url).openConnection();
                    c.setRequestMethod(method);
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(90000);
                    JSONObject h = new JSONObject(headers);
                    for (Iterator<String> it = h.keys(); it.hasNext(); ) {
                        String key = it.next();
                        c.setRequestProperty(key, h.getString(key));
                    }
                    if (!body.isEmpty()) {
                        c.setDoOutput(true);
                        try (OutputStream out = c.getOutputStream()) {
                            out.write(body.getBytes(StandardCharsets.UTF_8));
                        }
                    }
                    status = c.getResponseCode();
                    InputStream in = status >= 400 ? c.getErrorStream() : c.getInputStream();
                    text = in == null ? "" : readAll(in);
                } catch (Exception e) {
                    text = "ERROR " + e.getClass().getSimpleName();
                } finally {
                    if (c != null) c.disconnect();
                }
                reply(id, status, text);
            }).start();
        }

        @JavascriptInterface
        public String healthStatus() {
            if (Build.VERSION.SDK_INT < 34) return "no";
            return Health.granted(MainActivity.this) ? "ok" : "ask";
        }

        @JavascriptInterface
        public void connectHealth() {
            if (Build.VERSION.SDK_INT >= 34) {
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, "Pidiendo permisos…", Toast.LENGTH_SHORT).show();
                    requestPermissions(Health.PERMISSIONS, 3);
                });
            }
        }

        @JavascriptInterface
        public void keepAwake(boolean on) {
            runOnUiThread(() -> web.setKeepScreenOn(on));
        }

        @JavascriptInterface
        public void openHealth() {
            if (Build.VERSION.SDK_INT >= 34) {
                runOnUiThread(() -> {
                    if (!Health.openSettings(MainActivity.this)) {
                        Toast.makeText(MainActivity.this, "No pude abrirlo. Abre Health Connect (Ajustes > Seguridad y privacidad), toca Mi Salud y activa Permitir todo.", Toast.LENGTH_LONG).show();
                    }
                });
            }
        }

        @JavascriptInterface
        public void loadHealth() {
            if (Build.VERSION.SDK_INT >= 34) {
                runOnUiThread(() -> Health.read(MainActivity.this,
                        json -> web.evaluateJavascript("onHealth(" + json + ")", null)));
            }
        }

        @JavascriptInterface
        public String start(String sport, double goalKm, boolean voice) {
            if (!located()) {
                runOnUiThread(() -> requestPermissions(new String[]{
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, 2));
                return "permiso";
            }
            if (!getSystemService(LocationManager.class).isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
                return "gps";
            }
            startForegroundService(new Intent(MainActivity.this, TrackService.class)
                    .putExtra("sport", sport).putExtra("goal", goalKm).putExtra("voice", voice));
            return "ok";
        }

        @JavascriptInterface
        public void pause() { TrackService.togglePause(); }

        @JavascriptInterface
        public void stop() { stopService(new Intent(MainActivity.this, TrackService.class)); TrackService.clear(); }

        @JavascriptInterface
        public String state() {
            Location last = null;
            if (located()) {
                LocationManager lm = getSystemService(LocationManager.class);
                for (String provider : lm.getProviders(true)) {
                    Location l = lm.getLastKnownLocation(provider);
                    if (l != null && (last == null || l.getTime() > last.getTime())) last = l;
                }
            }
            return TrackService.state(last);
        }

        @JavascriptInterface
        public void setReminder(boolean on, int hour, int minute) {
            Reminder.save(MainActivity.this, on, hour, minute);
        }
    }
}
