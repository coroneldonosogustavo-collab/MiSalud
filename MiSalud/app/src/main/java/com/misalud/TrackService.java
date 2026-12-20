package com.misalud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Sigue el recorrido con el GPS, también con la pantalla apagada. */
public class TrackService extends Service implements LocationListener {
    private static final List<double[]> route = new ArrayList<>();
    private static boolean running, paused;
    private static String sport = "run";
    private static double meters, goal;
    private static long activeMs, since;
    private static Location last, here;

    private boolean voice, goalSaid;
    private int kmSaid;
    private TextToSpeech tts;
    private PowerManager.WakeLock lock;

    static synchronized void clear() {
        running = false;
        paused = false;
        meters = 0;
        activeMs = 0;
        last = null;
        here = null;
        route.clear();
    }

    static synchronized void togglePause() {
        if (!running) return;
        if (paused) {
            since = SystemClock.elapsedRealtime();
        } else {
            activeMs += SystemClock.elapsedRealtime() - since;
        }
        paused = !paused;
        last = null; // lo recorrido en pausa no cuenta
    }

    private static long elapsed() {
        return activeMs + (running && !paused ? SystemClock.elapsedRealtime() - since : 0);
    }

    static synchronized String state(Location known) {
        try {
            JSONArray points = new JSONArray();
            for (double[] p : route) points.put(new JSONArray().put(p[0]).put(p[1]));
            Location now = running ? here : known;
            return new JSONObject().put("running", running).put("paused", paused).put("sport", sport)
                    .put("secs", elapsed() / 1000).put("meters", meters).put("route", points)
                    .put("here", now == null ? JSONObject.NULL
                            : new JSONArray().put(now.getLatitude()).put(now.getLongitude()))
                    .toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || running) return START_NOT_STICKY;
        clear();
        synchronized (TrackService.class) {
            sport = i.getStringExtra("sport");
            goal = i.getDoubleExtra("goal", 0);
            since = SystemClock.elapsedRealtime();
            running = true;
        }
        voice = i.getBooleanExtra("voice", true);

        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("gps", "Actividad en curso", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "gps")
                .setSmallIcon(R.drawable.icon)
                .setContentTitle("Mi Salud está registrando tu recorrido")
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_IMMUTABLE))
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
        } else {
            startForeground(2, n);
        }

        lock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "misalud:gps");
        lock.acquire(6 * 60 * 60 * 1000L);
        if (voice) {
            tts = new TextToSpeech(this, status -> {
                if (status == TextToSpeech.SUCCESS) tts.setLanguage(new Locale("es", "ES"));
            });
        }
        try {
            getSystemService(LocationManager.class).requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 2000, 0, this, Looper.getMainLooper());
        } catch (SecurityException e) {
            clear();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onLocationChanged(Location l) {
        synchronized (TrackService.class) {
            if (l.getAccuracy() > 25) return;
            here = l;
            if (paused) return;
            if (last == null) {
                last = l;
                route.add(new double[]{l.getLatitude(), l.getLongitude()});
                return;
            }
            double d = last.distanceTo(l);
            double secs = (l.getElapsedRealtimeNanos() - last.getElapsedRealtimeNanos()) / 1e9;
            // ignora temblores del GPS y saltos imposibles a pie
            if (d < 4 || secs <= 0 || d / secs > 12) return;
            meters += d;
            last = l;
            route.add(new double[]{l.getLatitude(), l.getLongitude()});
        }
        announce();
    }

    private void announce() {
        if (tts == null) return;
        int km = (int) (meters / 1000);
        if (goal > 0 && !goalSaid && meters >= goal * 1000) {
            goalSaid = true;
            kmSaid = km;
            tts.speak("Meta cumplida. Felicitaciones", TextToSpeech.QUEUE_ADD, null, "meta");
        } else if (km > kmSaid) {
            kmSaid = km;
            tts.speak(km + (km == 1 ? " kilómetro en " : " kilómetros en ") + (elapsed() / 60000) + " minutos",
                    TextToSpeech.QUEUE_ADD, null, "km");
        }
    }

    @Override
    public void onStatusChanged(String provider, int status, Bundle extras) { }

    @Override
    public void onProviderEnabled(String provider) { }

    @Override
    public void onProviderDisabled(String provider) { }

    @Override
    public void onDestroy() {
        getSystemService(LocationManager.class).removeUpdates(this);
        if (tts != null) tts.shutdown();
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }
}
