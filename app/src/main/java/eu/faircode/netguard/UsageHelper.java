package eu.faircode.netguard;

import android.annotation.SuppressLint;
import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Process;
import android.telephony.TelephonyManager;

import java.util.Calendar;
import java.util.Locale;

public class UsageHelper {
    public static final int DAY = 0, WEEK = 1, MONTH = 2;

    public static boolean hasAccess(Context c) {
        AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
        int m = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), c.getPackageName());
        return m == AppOpsManager.MODE_ALLOWED;
    }

    public static long startOf(int range) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        if (range == WEEK) cal.add(Calendar.DAY_OF_YEAR, -6);
        if (range == MONTH) cal.set(Calendar.DAY_OF_MONTH, 1);
        return cal.getTimeInMillis();
    }

    @SuppressLint({"MissingPermission", "HardwareIds"})
    private static String subscriber(Context c, int type) {
        if (type != ConnectivityManager.TYPE_MOBILE || Build.VERSION.SDK_INT >= 29) return null;
        try {
            TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
            return tm.getSubscriberId();
        } catch (Throwable ex) {
            return null;
        }
    }

    public static long forUid(Context c, int uid, int type, int range) {
        long total = 0;
        try {
            NetworkStatsManager nsm = (NetworkStatsManager) c.getSystemService(Context.NETWORK_STATS_SERVICE);
            NetworkStats stats = nsm.queryDetailsForUid(type, subscriber(c, type),
                    startOf(range), System.currentTimeMillis(), uid);
            NetworkStats.Bucket b = new NetworkStats.Bucket();
            while (stats.hasNextBucket()) {
                stats.getNextBucket(b);
                total += b.getRxBytes() + b.getTxBytes();
            }
            stats.close();
        } catch (Throwable ignored) {
        }
        return total;
    }

    public static long forDevice(Context c, int type, int range) {
        try {
            NetworkStatsManager nsm = (NetworkStatsManager) c.getSystemService(Context.NETWORK_STATS_SERVICE);
            NetworkStats.Bucket b = nsm.querySummaryForDevice(type, subscriber(c, type),
                    startOf(range), System.currentTimeMillis());
            return b.getRxBytes() + b.getTxBytes();
        } catch (Throwable ex) {
            return 0;
        }
    }

    public static String format(long bytes) {
        if (bytes < 1024L * 1024) return String.format(Locale.US, "%d KB", bytes / 1024);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.0f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }
}
