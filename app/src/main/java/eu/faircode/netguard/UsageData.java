package eu.faircode.netguard;

/*
    Data usage queries (hourly / daily buckets, per app) for the NetShield usage screens.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.Manifest;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.os.Build;
import android.telephony.TelephonyManager;
import android.text.format.DateUtils;
import android.util.Log;

import java.util.Calendar;
import java.util.HashMap;
import java.util.Map;

class UsageData {
    private static final String TAG = "NetGuard.UsageData";

    static final int RANGE_DAY = 0;
    static final int RANGE_WEEK = 1;
    static final int RANGE_MONTH = 2;

    static final int ALL = -1;

    // Special uids reported by NetworkStats (API 24+), written as literals for minSdk 23
    static final int UID_REMOVED = -4;
    static final int UID_TETHERING = -5;

    static class Result {
        int range;
        boolean hourly;
        long start;
        long end;
        long[] wifi;    // per bucket, rx + tx
        long[] mobile;  // per bucket, rx + tx
        long wifiRx, wifiTx, mobileRx, mobileTx;

        long wifiTotal() {
            return wifiRx + wifiTx;
        }

        long mobileTotal() {
            return mobileRx + mobileTx;
        }
    }

    static class Item {
        int uid;
        String name;
        Drawable icon;
        long wifi;
        long mobile;

        long total() {
            return wifi + mobile;
        }
    }

    static class Label {
        String name;
        Drawable icon;
        String packageName;
    }

    static long startOfDay(int daysAgo) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_YEAR, -daysAgo);
        return cal.getTimeInMillis();
    }

    static long rangeStart(int range) {
        if (range == RANGE_WEEK)
            return startOfDay(6);
        if (range == RANGE_MONTH)
            return startOfDay(29);
        return startOfDay(0);
    }

    // Bucket boundaries: n + 1 values
    private static long[] boundaries(int range) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(rangeStart(range));
        int n = (range == RANGE_DAY ? 24 : (range == RANGE_WEEK ? 7 : 30));
        long[] b = new long[n + 1];
        for (int i = 0; i <= n; i++) {
            b[i] = cal.getTimeInMillis();
            if (range == RANGE_DAY)
                cal.add(Calendar.HOUR_OF_DAY, 1);
            else
                cal.add(Calendar.DAY_OF_YEAR, 1);
        }
        return b;
    }

    static String subscriberId(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            return null;
        try {
            if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE)
                    == PackageManager.PERMISSION_GRANTED) {
                TelephonyManager tm = (TelephonyManager) context.getSystemService(Context.TELEPHONY_SERVICE);
                return tm.getSubscriberId();
            }
        } catch (Throwable ex) {
            Log.w(TAG, ex.toString());
        }
        return null;
    }

    // Usage over time for all apps (uid = ALL) or for one uid
    static Result query(Context context, int range, int uid) {
        NetworkStatsManager nsm = (NetworkStatsManager) context.getSystemService(Context.NETWORK_STATS_SERVICE);
        String subscriber = subscriberId(context);
        long now = System.currentTimeMillis();
        long[] b = boundaries(range);
        int n = b.length - 1;

        Result r = new Result();
        r.range = range;
        r.hourly = (range == RANGE_DAY);
        r.start = b[0];
        r.end = b[n];
        r.wifi = new long[n];
        r.mobile = new long[n];

        for (int i = 0; i < n; i++) {
            if (b[i] >= now)
                break;
            long s = b[i];
            long e = Math.min(b[i + 1], now);
            long[] w = bytes(nsm, ConnectivityManager.TYPE_WIFI, null, s, e, uid);
            long[] m = bytes(nsm, ConnectivityManager.TYPE_MOBILE, subscriber, s, e, uid);
            r.wifi[i] = w[0] + w[1];
            r.mobile[i] = m[0] + m[1];
            r.wifiRx += w[0];
            r.wifiTx += w[1];
            r.mobileRx += m[0];
            r.mobileTx += m[1];
        }
        return r;
    }

    private static long[] bytes(NetworkStatsManager nsm, int type, String subscriber,
                                long start, long end, int uid) {
        long rx = 0;
        long tx = 0;
        NetworkStats stats = null;
        try {
            if (uid == ALL) {
                NetworkStats.Bucket bucket = nsm.querySummaryForDevice(type, subscriber, start, end);
                rx = bucket.getRxBytes();
                tx = bucket.getTxBytes();
            } else {
                stats = nsm.queryDetailsForUid(type, subscriber, start, end, uid);
                NetworkStats.Bucket bucket = new NetworkStats.Bucket();
                while (stats.hasNextBucket()) {
                    stats.getNextBucket(bucket);
                    rx += bucket.getRxBytes();
                    tx += bucket.getTxBytes();
                }
            }
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString());
        } finally {
            if (stats != null)
                stats.close();
        }
        return new long[]{rx, tx};
    }

    // uid -> {wifiRx, wifiTx, mobileRx, mobileTx}
    static Map<Integer, long[]> perApp(Context context, long start, long end) {
        NetworkStatsManager nsm = (NetworkStatsManager) context.getSystemService(Context.NETWORK_STATS_SERVICE);
        Map<Integer, long[]> map = new HashMap<>();
        collect(nsm, ConnectivityManager.TYPE_WIFI, null, start, end, map, 0);
        collect(nsm, ConnectivityManager.TYPE_MOBILE, subscriberId(context), start, end, map, 2);
        return map;
    }

    private static void collect(NetworkStatsManager nsm, int type, String subscriber,
                                long start, long end, Map<Integer, long[]> map, int offset) {
        NetworkStats stats = null;
        try {
            stats = nsm.querySummary(type, subscriber, start, end);
            NetworkStats.Bucket bucket = new NetworkStats.Bucket();
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket);
                long[] v = map.get(bucket.getUid());
                if (v == null) {
                    v = new long[4];
                    map.put(bucket.getUid(), v);
                }
                v[offset] += bucket.getRxBytes();
                v[offset + 1] += bucket.getTxBytes();
            }
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString());
        } finally {
            if (stats != null)
                stats.close();
        }
    }

    static Label label(Context context, int uid) {
        PackageManager pm = context.getPackageManager();
        Label label = new Label();
        try {
            if (uid == UID_REMOVED)
                label.name = context.getString(R.string.usage_removed);
            else if (uid == UID_TETHERING)
                label.name = context.getString(R.string.usage_tethering);
            else if (uid == 0)
                label.name = context.getString(R.string.usage_system);
            else {
                String[] packages = pm.getPackagesForUid(uid);
                if (packages != null && packages.length > 0) {
                    ApplicationInfo info = pm.getApplicationInfo(packages[0], 0);
                    label.packageName = packages[0];
                    label.name = pm.getApplicationLabel(info).toString();
                    if (packages.length > 1)
                        label.name += " +" + (packages.length - 1);
                    label.icon = pm.getApplicationIcon(info);
                }
            }
        } catch (Throwable ex) {
            Log.w(TAG, ex.toString());
        }
        if (label.name == null)
            label.name = "uid " + uid;
        return label;
    }

    // Axis texts and their positions (in bar slots) for the chart
    static void applyAxis(Context context, UsageChartView chart, Result r) {
        if (r.hourly) {
            chart.setAxis(new String[]{"00:00", "06:00", "12:00", "18:00", "24:00"},
                    new float[]{0, 6, 12, 18, 24});
        } else if (r.range == RANGE_WEEK) {
            String[] texts = new String[7];
            float[] pos = new float[7];
            Calendar cal = Calendar.getInstance();
            cal.setTimeInMillis(r.start);
            for (int i = 0; i < 7; i++) {
                texts[i] = DateUtils.formatDateTime(context, cal.getTimeInMillis(),
                        DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY);
                pos[i] = i + 0.5f;
                cal.add(Calendar.DAY_OF_YEAR, 1);
            }
            chart.setAxis(texts, pos);
        } else {
            int[] idx = new int[]{0, 7, 14, 21, 29};
            String[] texts = new String[idx.length];
            float[] pos = new float[idx.length];
            for (int i = 0; i < idx.length; i++) {
                Calendar cal = Calendar.getInstance();
                cal.setTimeInMillis(r.start);
                cal.add(Calendar.DAY_OF_YEAR, idx[i]);
                texts[i] = DateUtils.formatDateTime(context, cal.getTimeInMillis(),
                        DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_NO_YEAR);
                pos[i] = idx[i] + 0.5f;
            }
            chart.setAxis(texts, pos);
        }
    }

    static String periodText(Context context, Result r) {
        int flags = DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH | DateUtils.FORMAT_NO_YEAR;
        if (r.range == RANGE_DAY)
            return DateUtils.formatDateTime(context, r.start, flags | DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY);
        return DateUtils.formatDateRange(context, r.start, Math.min(r.end, System.currentTimeMillis()), flags);
    }
}
