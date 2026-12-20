package com.misalud;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.health.connect.AggregateRecordsRequest;
import android.health.connect.AggregateRecordsResponse;
import android.health.connect.HealthConnectException;
import android.health.connect.HealthConnectManager;
import android.health.connect.ReadRecordsRequestUsingFilters;
import android.health.connect.ReadRecordsResponse;
import android.health.connect.TimeInstantRangeFilter;
import android.health.connect.datatypes.ActiveCaloriesBurnedRecord;
import android.health.connect.datatypes.ExerciseSessionRecord;
import android.health.connect.datatypes.HeartRateRecord;
import android.health.connect.datatypes.SleepSessionRecord;
import android.health.connect.datatypes.StepsRecord;
import android.health.connect.datatypes.units.Energy;
import android.os.OutcomeReceiver;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Lee de Health Connect lo que envía el reloj: pasos, calorías activas y sueño (Android 14 o más). */
class Health {
    static final String[] PERMISSIONS = {
            "android.permission.health.READ_STEPS",
            "android.permission.health.READ_SLEEP",
            "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
            "android.permission.health.READ_EXERCISE",
            "android.permission.health.READ_HEART_RATE"};
    private static final int DAYS = 7;

    static boolean granted(Context c) {
        for (String p : PERMISSIONS) {
            if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    /** Intenta varias formas de abrir Health Connect; devuelve true si alguna abrió algo. */
    static boolean openSettings(Context c) {
        List<Intent> tries = new ArrayList<>();
        tries.add(new Intent(HealthConnectManager.ACTION_MANAGE_HEALTH_PERMISSIONS)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, c.getPackageName()));
        tries.add(new Intent("android.health.connect.action.HEALTH_HOME_SETTINGS"));
        tries.add(new Intent("androidx.health.ACTION_HEALTH_CONNECT_SETTINGS"));
        tries.add(new Intent("android.settings.HEALTH_CONNECT_SETTINGS"));
        Intent app = c.getPackageManager().getLaunchIntentForPackage("com.google.android.apps.healthdata");
        if (app != null) tries.add(app);
        for (Intent i : tries) {
            try {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
                return true;
            } catch (Exception e) {
                Log.w("MiSalud", "No abrió: " + i.getAction(), e);
            }
        }
        return false;
    }

    /** Reúne los últimos días y entrega un JSON cuando todas las consultas terminan. */
    static void read(Context c, Consumer<String> done) {
        HealthConnectManager manager = c.getSystemService(HealthConnectManager.class);
        if (manager == null) return;
        Executor main = c.getMainExecutor();
        JSONObject all = new JSONObject();
        int[] pending = {DAYS * 2 + 2};
        Runnable next = () -> {
            if (--pending[0] == 0) done.accept(all.toString());
        };
        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);

        readWorkouts(manager, main, zone, today, all, pending, next);
        readSleep(manager, main, zone, today, all, next);

        for (int i = 0; i < DAYS; i++) {
            LocalDate date = today.minusDays(i);
            JSONObject day = new JSONObject();
            put(all, date.toString(), day);
            TimeInstantRangeFilter whole = range(date.atStartOfDay(zone).toInstant(),
                    date.plusDays(1).atStartOfDay(zone).toInstant());
            // la noche cuenta para el día en que te despiertas
            TimeInstantRangeFilter night = range(date.minusDays(1).atTime(18, 0).atZone(zone).toInstant(),
                    date.atTime(18, 0).atZone(zone).toInstant());

            manager.aggregate(
                    new AggregateRecordsRequest.Builder<Long>(whole)
                            .addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build(),
                    main, new OutcomeReceiver<AggregateRecordsResponse<Long>, HealthConnectException>() {
                        @Override
                        public void onResult(AggregateRecordsResponse<Long> r) {
                            Long steps = r.get(StepsRecord.STEPS_COUNT_TOTAL);
                            if (steps != null) put(day, "steps", steps);
                            next.run();
                        }

                        @Override
                        public void onError(HealthConnectException e) {
                            Log.w("MiSalud", "Pasos", e); put(all, "_err", "Pasos: " + e.getClass().getSimpleName() + " " + e.getMessage());
                            next.run();
                        }
                    });

            manager.aggregate(
                    new AggregateRecordsRequest.Builder<Energy>(whole)
                            .addAggregationType(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL).build(),
                    main, new OutcomeReceiver<AggregateRecordsResponse<Energy>, HealthConnectException>() {
                        @Override
                        public void onResult(AggregateRecordsResponse<Energy> r) {
                            Energy energy = r.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL);
                            // viene en calorías; la app usa kilocalorías
                            if (energy != null) put(day, "kcal", Math.round(energy.getInCalories() / 1000));
                            next.run();
                        }

                        @Override
                        public void onError(HealthConnectException e) {
                            Log.w("MiSalud", "Calorías", e); put(all, "_err", "Calorías: " + e.getClass().getSimpleName() + " " + e.getMessage());
                            next.run();
                        }
                    });

        }
    }

    /** Lee las sesiones de sueño de los últimos días; la app las reparte por el día en que te despiertas. */
    private static void readSleep(HealthConnectManager manager, Executor main, ZoneId zone,
                                  LocalDate today, JSONObject all, Runnable next) {
        TimeInstantRangeFilter span = range(today.minusDays(DAYS + 2).atStartOfDay(zone).toInstant(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
        manager.readRecords(
                new ReadRecordsRequestUsingFilters.Builder<>(SleepSessionRecord.class)
                        .setTimeRangeFilter(span).build(),
                main, new OutcomeReceiver<ReadRecordsResponse<SleepSessionRecord>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<SleepSessionRecord> r) {
                        JSONArray arr = new JSONArray();
                        for (SleepSessionRecord s : r.getRecords()) {
                            JSONObject o = new JSONObject();
                            put(o, "s", s.getStartTime().toEpochMilli());
                            put(o, "e", s.getEndTime().toEpochMilli());
                            put(o, "p", s.getMetadata().getDataOrigin().getPackageName());
                            arr.put(o);
                        }
                        put(all, "_sl", arr);
                        next.run();
                    }

                    @Override
                    public void onError(HealthConnectException e) {
                        Log.w("MiSalud", "Sueño", e);
                        put(all, "_err", "Sueño: " + e.getClass().getSimpleName() + " " + e.getMessage());
                        next.run();
                    }
                });
    }

    private static void readWorkouts(HealthConnectManager manager, Executor main, ZoneId zone,
                                     LocalDate today, JSONObject all, int[] pending, Runnable next) {
        TimeInstantRangeFilter month = range(today.minusDays(29).atStartOfDay(zone).toInstant(),
                today.plusDays(1).atStartOfDay(zone).toInstant());
        manager.readRecords(
                new ReadRecordsRequestUsingFilters.Builder<>(ExerciseSessionRecord.class)
                        .setTimeRangeFilter(month).build(),
                main, new OutcomeReceiver<ReadRecordsResponse<ExerciseSessionRecord>, HealthConnectException>() {
                    @Override
                    public void onResult(ReadRecordsResponse<ExerciseSessionRecord> r) {
                        JSONArray arr = new JSONArray();
                        put(all, "_ex", arr);
                        List<ExerciseSessionRecord> list = r.getRecords();
                        pending[0] += list.size() * 2;
                        for (ExerciseSessionRecord s : list) {
                            JSONObject o = new JSONObject();
                            put(o, "start", s.getStartTime().toEpochMilli());
                            put(o, "end", s.getEndTime().toEpochMilli());
                            put(o, "type", s.getExerciseType());
                            put(o, "title", s.getTitle() == null ? "" : s.getTitle().toString());
                            arr.put(o);
                            TimeInstantRangeFilter span = range(s.getStartTime(), s.getEndTime());
                            manager.aggregate(
                                    new AggregateRecordsRequest.Builder<Energy>(span)
                                            .addAggregationType(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL).build(),
                                    main, new OutcomeReceiver<AggregateRecordsResponse<Energy>, HealthConnectException>() {
                                        @Override
                                        public void onResult(AggregateRecordsResponse<Energy> a) {
                                            Energy e = a.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL);
                                            if (e != null) put(o, "kcal", Math.round(e.getInCalories() / 1000));
                                            next.run();
                                        }

                                        @Override
                                        public void onError(HealthConnectException e) {
                                            next.run();
                                        }
                                    });
                            manager.aggregate(
                                    new AggregateRecordsRequest.Builder<Long>(span)
                                            .addAggregationType(HeartRateRecord.BPM_AVG).build(),
                                    main, new OutcomeReceiver<AggregateRecordsResponse<Long>, HealthConnectException>() {
                                        @Override
                                        public void onResult(AggregateRecordsResponse<Long> a) {
                                            Long bpm = a.get(HeartRateRecord.BPM_AVG);
                                            if (bpm != null) put(o, "hr", bpm);
                                            next.run();
                                        }

                                        @Override
                                        public void onError(HealthConnectException e) {
                                            next.run();
                                        }
                                    });
                        }
                        next.run();
                    }

                    @Override
                    public void onError(HealthConnectException e) {
                        Log.w("MiSalud", "Entrenamientos", e);
                        put(all, "_err", "Entrenamientos: " + e.getClass().getSimpleName() + " " + e.getMessage());
                        next.run();
                    }
                });
    }

    /** Suma el sueño sin contar dos veces lo que registran dos apps a la vez. */
    private static long minutes(List<SleepSessionRecord> records) {
        List<SleepSessionRecord> sorted = new ArrayList<>(records);
        sorted.sort((a, b) -> a.getStartTime().compareTo(b.getStartTime()));
        long seconds = 0;
        Instant covered = Instant.EPOCH;
        for (SleepSessionRecord s : sorted) {
            Instant from = s.getStartTime().isAfter(covered) ? s.getStartTime() : covered;
            if (s.getEndTime().isAfter(from)) {
                seconds += s.getEndTime().getEpochSecond() - from.getEpochSecond();
                covered = s.getEndTime();
            }
        }
        return seconds / 60;
    }

    private static TimeInstantRangeFilter range(Instant from, Instant to) {
        return new TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build();
    }

    private static void put(JSONObject o, String key, Object value) {
        try {
            o.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }
}
