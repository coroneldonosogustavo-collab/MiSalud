package com.misalud;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import java.util.Calendar;

/** Aviso de cada lunes para registrar el peso. */
public class Reminder extends BroadcastReceiver {
    private static final String WEIGH = "com.misalud.PESO";

    @Override
    public void onReceive(Context c, Intent i) {
        if (WEIGH.equals(i.getAction())) {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("peso", "Registro de peso",
                    NotificationManager.IMPORTANCE_DEFAULT));
            PendingIntent open = PendingIntent.getActivity(c, 0,
                    new Intent(c, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
            nm.notify(1, new Notification.Builder(c, "peso")
                    .setSmallIcon(R.drawable.icon)
                    .setContentTitle("Es lunes: registra tu peso")
                    .setContentText("Toca para anotarlo en Mi Salud")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build());
        }
        schedule(c);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("aviso", Context.MODE_PRIVATE);
    }

    static void save(Context c, boolean on, int hour, int minute) {
        prefs(c).edit().putBoolean("on", on).putInt("hour", hour).putInt("minute", minute).apply();
        schedule(c);
    }

    static void schedule(Context c) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        PendingIntent p = PendingIntent.getBroadcast(c, 1,
                new Intent(c, Reminder.class).setAction(WEIGH),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        am.cancel(p);
        if (!prefs(c).getBoolean("on", true)) return;
        Calendar t = Calendar.getInstance();
        t.set(Calendar.HOUR_OF_DAY, prefs(c).getInt("hour", 8));
        t.set(Calendar.MINUTE, prefs(c).getInt("minute", 0));
        t.set(Calendar.SECOND, 0);
        while (t.get(Calendar.DAY_OF_WEEK) != Calendar.MONDAY || t.getTimeInMillis() <= System.currentTimeMillis()) {
            t.add(Calendar.DAY_OF_YEAR, 1);
        }
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t.getTimeInMillis(), p);
    }
}
