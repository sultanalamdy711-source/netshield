package eu.faircode.netguard;

/*
    Data usage screen (today / 7 days / 30 days), per app and in total.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.Manifest;
import android.app.AppOpsManager;
import android.app.usage.NetworkStats;
import android.app.usage.NetworkStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ActivityUsage extends AppCompatActivity {
    private static final String TAG = "NetGuard.Usage";

    private static final int RANGE_DAY = 0;
    private static final int RANGE_WEEK = 1;
    private static final int RANGE_MONTH = 2;

    // Special uids reported by NetworkStats (API 24+), written as literals for minSdk 23
    private static final int UID_REMOVED = -4;
    private static final int UID_TETHERING = -5;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    // One map per range: uid -> {wifiBytes, mobileBytes}
    private final List<Map<Integer, long[]>> data = new ArrayList<>();
    private final Map<Integer, String> names = new HashMap<>();
    private final Map<Integer, Drawable> icons = new HashMap<>();

    private int range = RANGE_DAY;
    private boolean destroyed = false;

    private View llPermission;
    private View llContent;
    private TextView tvTotal;
    private TextView tvSplit;
    private TextView tvEmpty;
    private ListView lvUsage;
    private ItemAdapter adapter;

    private static class Item {
        int uid;
        String name;
        Drawable icon;
        long wifi;
        long mobile;

        long total() {
            return wifi + mobile;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.usage);

        getSupportActionBar().setTitle(R.string.usage_title);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        llPermission = findViewById(R.id.llPermission);
        llContent = findViewById(R.id.llContent);
        tvTotal = findViewById(R.id.tvTotal);
        tvSplit = findViewById(R.id.tvSplit);
        tvEmpty = findViewById(R.id.tvEmpty);
        lvUsage = findViewById(R.id.lvUsage);
        RadioGroup rgRange = findViewById(R.id.rgRange);
        Button btnGrant = findViewById(R.id.btnGrant);

        adapter = new ItemAdapter(this);
        lvUsage.setAdapter(adapter);

        rgRange.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (checkedId == R.id.rbWeek)
                    range = RANGE_WEEK;
                else if (checkedId == R.id.rbMonth)
                    range = RANGE_MONTH;
                else
                    range = RANGE_DAY;
                render();
            }
        });

        lvUsage.setOnItemClickListener(new android.widget.AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(android.widget.AdapterView<?> parent, View view, int position, long id) {
                showDetails(adapter.getItem(position));
            }
        });

        btnGrant.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openUsageAccessSettings();
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hasUsagePermission()) {
            llPermission.setVisibility(View.GONE);
            llContent.setVisibility(View.VISIBLE);
            load();
        } else {
            llPermission.setVisibility(View.VISIBLE);
            llContent.setVisibility(View.GONE);
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        executor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private boolean hasUsagePermission() {
        AppOpsManager appOps = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
        int mode;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            mode = appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), getPackageName());
        else
            mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(), getPackageName());
        if (mode == AppOpsManager.MODE_DEFAULT)
            return checkCallingOrSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS)
                    == PackageManager.PERMISSION_GRANTED;
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    private void openUsageAccessSettings() {
        try {
            Intent intent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
            intent.setData(Uri.parse("package:" + getPackageName()));
            startActivity(intent);
        } catch (Throwable ex) {
            Log.w(TAG, ex.toString());
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            } catch (Throwable ex2) {
                Log.e(TAG, ex2.toString());
            }
        }
    }

    private static long startOfDay(int daysAgo) {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        cal.add(Calendar.DAY_OF_YEAR, -daysAgo);
        return cal.getTimeInMillis();
    }

    private void load() {
        final Context context = getApplicationContext();
        executor.submit(new Runnable() {
            @Override
            public void run() {
                NetworkStatsManager nsm =
                        (NetworkStatsManager) context.getSystemService(Context.NETWORK_STATS_SERVICE);
                long end = System.currentTimeMillis();

                final List<Map<Integer, long[]>> result = new ArrayList<>();
                result.add(query(context, nsm, startOfDay(0), end));  // today
                result.add(query(context, nsm, startOfDay(6), end));  // last 7 days
                result.add(query(context, nsm, startOfDay(29), end)); // last 30 days

                final Map<Integer, String> newNames = new HashMap<>();
                final Map<Integer, Drawable> newIcons = new HashMap<>();
                for (Map<Integer, long[]> map : result)
                    for (Integer uid : map.keySet())
                        if (!newNames.containsKey(uid))
                            resolve(context, uid, newNames, newIcons);

                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed)
                            return;
                        data.clear();
                        data.addAll(result);
                        names.putAll(newNames);
                        icons.putAll(newIcons);
                        render();
                    }
                });
            }
        });
    }

    private Map<Integer, long[]> query(Context context, NetworkStatsManager nsm, long start, long end) {
        Map<Integer, long[]> map = new HashMap<>();
        collect(nsm, ConnectivityManager.TYPE_WIFI, null, start, end, map, 0);
        collect(nsm, ConnectivityManager.TYPE_MOBILE, subscriberId(context), start, end, map, 1);
        return map;
    }

    private String subscriberId(Context context) {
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

    private void collect(NetworkStatsManager nsm, int type, String subscriber,
                         long start, long end, Map<Integer, long[]> map, int index) {
        NetworkStats stats = null;
        try {
            stats = nsm.querySummary(type, subscriber, start, end);
            NetworkStats.Bucket bucket = new NetworkStats.Bucket();
            while (stats.hasNextBucket()) {
                stats.getNextBucket(bucket);
                long[] values = map.get(bucket.getUid());
                if (values == null) {
                    values = new long[2];
                    map.put(bucket.getUid(), values);
                }
                values[index] += bucket.getRxBytes() + bucket.getTxBytes();
            }
        } catch (Throwable ex) {
            Log.e(TAG, ex.toString() + "\n" + Log.getStackTraceString(ex));
        } finally {
            if (stats != null)
                stats.close();
        }
    }

    private void resolve(Context context, int uid, Map<Integer, String> outNames,
                         Map<Integer, Drawable> outIcons) {
        PackageManager pm = context.getPackageManager();
        String name = null;
        Drawable icon = null;
        try {
            if (uid == UID_REMOVED)
                name = getString(R.string.usage_removed);
            else if (uid == UID_TETHERING)
                name = getString(R.string.usage_tethering);
            else if (uid == 0)
                name = getString(R.string.usage_system);
            else {
                String[] packages = pm.getPackagesForUid(uid);
                if (packages != null && packages.length > 0) {
                    ApplicationInfo info = pm.getApplicationInfo(packages[0], 0);
                    name = pm.getApplicationLabel(info).toString();
                    if (packages.length > 1)
                        name += " +" + (packages.length - 1);
                    icon = pm.getApplicationIcon(info);
                }
            }
        } catch (Throwable ex) {
            Log.w(TAG, ex.toString());
        }
        if (name == null)
            name = "uid " + uid;
        outNames.put(uid, name);
        if (icon != null)
            outIcons.put(uid, icon);
    }

    private List<Item> items(int forRange) {
        List<Item> list = new ArrayList<>();
        if (forRange >= data.size())
            return list;
        for (Map.Entry<Integer, long[]> entry : data.get(forRange).entrySet()) {
            long[] v = entry.getValue();
            if (v[0] + v[1] <= 0)
                continue;
            Item item = new Item();
            item.uid = entry.getKey();
            item.name = names.get(item.uid);
            item.icon = icons.get(item.uid);
            item.wifi = v[0];
            item.mobile = v[1];
            list.add(item);
        }
        Collections.sort(list, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return Long.compare(b.total(), a.total());
            }
        });
        return list;
    }

    private void render() {
        List<Item> list = items(range);
        long wifi = 0;
        long mobile = 0;
        for (Item item : list) {
            wifi += item.wifi;
            mobile += item.mobile;
        }

        tvTotal.setText(Formatter.formatShortFileSize(this, wifi + mobile));
        tvSplit.setText(getString(R.string.usage_wifi) + ": " + Formatter.formatShortFileSize(this, wifi) +
                "   |   " + getString(R.string.usage_mobile) + ": " + Formatter.formatShortFileSize(this, mobile));

        adapter.clear();
        adapter.addAll(list);
        adapter.notifyDataSetChanged();
        tvEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void showDetails(Item selected) {
        if (selected == null)
            return;
        String[] labels = new String[]{
                getString(R.string.usage_today),
                getString(R.string.usage_week),
                getString(R.string.usage_month)};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            long wifi = 0;
            long mobile = 0;
            if (i < data.size()) {
                long[] v = data.get(i).get(selected.uid);
                if (v != null) {
                    wifi = v[0];
                    mobile = v[1];
                }
            }
            sb.append(labels[i]).append(": ")
                    .append(Formatter.formatShortFileSize(this, wifi + mobile)).append('\n')
                    .append("   ").append(getString(R.string.usage_wifi)).append(" ")
                    .append(Formatter.formatShortFileSize(this, wifi))
                    .append("  |  ").append(getString(R.string.usage_mobile)).append(" ")
                    .append(Formatter.formatShortFileSize(this, mobile)).append("\n\n");
        }
        new AlertDialog.Builder(this)
                .setTitle(selected.name)
                .setMessage(sb.toString().trim())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private class ItemAdapter extends ArrayAdapter<Item> {
        ItemAdapter(Context context) {
            super(context, 0);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null)
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.usage_item, parent, false);
            Item item = getItem(position);
            ImageView ivIcon = convertView.findViewById(R.id.ivIcon);
            TextView tvName = convertView.findViewById(R.id.tvName);
            TextView tvDetail = convertView.findViewById(R.id.tvDetail);
            TextView tvItemTotal = convertView.findViewById(R.id.tvItemTotal);

            if (item.icon != null)
                ivIcon.setImageDrawable(item.icon);
            else
                ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
            tvName.setText(item.name);
            tvDetail.setText(getString(R.string.usage_wifi) + " " + Formatter.formatShortFileSize(getContext(), item.wifi) +
                    "  |  " + getString(R.string.usage_mobile) + " " + Formatter.formatShortFileSize(getContext(), item.mobile));
            tvItemTotal.setText(Formatter.formatShortFileSize(getContext(), item.total()));
            return convertView;
        }
    }
}
