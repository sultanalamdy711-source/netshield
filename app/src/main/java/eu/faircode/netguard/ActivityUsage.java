package eu.faircode.netguard;

/*
    Data usage screen: hourly/daily chart, totals and per-app list.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.Manifest;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.text.format.Formatter;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ActivityUsage extends AppCompatActivity {
    private static final String TAG = "NetGuard.Usage";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final Map<Integer, UsageData.Result> results = new HashMap<>();
    private final Map<Integer, Map<Integer, long[]>> apps = new HashMap<>();
    private final Map<Integer, UsageData.Label> labels = new HashMap<>();

    private int range = UsageData.RANGE_DAY;
    private boolean destroyed = false;

    private View llPermission;
    private ListView lvUsage;
    private UsageChartView chart;
    private UsageDonutView donut;
    private TextView tvPeriod;
    private TextView tvDown;
    private TextView tvUp;
    private TextView tvMobile;
    private TextView tvWifi;
    private TextView tvEmpty;
    private ItemAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.usage);

        getSupportActionBar().setTitle(R.string.usage_title);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        llPermission = findViewById(R.id.llPermission);
        lvUsage = findViewById(R.id.lvUsage);
        Button btnGrant = findViewById(R.id.btnGrant);

        View header = LayoutInflater.from(this).inflate(R.layout.usage_header, lvUsage, false);
        lvUsage.addHeaderView(header, null, false);

        chart = header.findViewById(R.id.chart);
        donut = header.findViewById(R.id.donut);
        tvPeriod = header.findViewById(R.id.tvPeriod);
        tvDown = header.findViewById(R.id.tvDown);
        tvUp = header.findViewById(R.id.tvUp);
        tvMobile = header.findViewById(R.id.tvMobile);
        tvWifi = header.findViewById(R.id.tvWifi);
        tvEmpty = header.findViewById(R.id.tvEmpty);
        RadioGroup rgRange = header.findViewById(R.id.rgRange);

        adapter = new ItemAdapter(this);
        lvUsage.setAdapter(adapter);

        rgRange.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (checkedId == R.id.rbWeek)
                    range = UsageData.RANGE_WEEK;
                else if (checkedId == R.id.rbMonth)
                    range = UsageData.RANGE_MONTH;
                else
                    range = UsageData.RANGE_DAY;
                request(range);
            }
        });

        lvUsage.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                Object o = parent.getItemAtPosition(position);
                if (o instanceof UsageData.Item) {
                    UsageData.Item item = (UsageData.Item) o;
                    Intent intent = new Intent(ActivityUsage.this, ActivityUsageApp.class);
                    intent.putExtra(ActivityUsageApp.EXTRA_UID, item.uid);
                    intent.putExtra(ActivityUsageApp.EXTRA_NAME, item.name);
                    intent.putExtra(ActivityUsageApp.EXTRA_RANGE, range);
                    startActivity(intent);
                }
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
            lvUsage.setVisibility(View.VISIBLE);
            results.clear();
            apps.clear();
            request(range);
        } else {
            llPermission.setVisibility(View.VISIBLE);
            lvUsage.setVisibility(View.GONE);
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

    private void request(final int r) {
        if (results.containsKey(r)) {
            render();
            return;
        }
        final Context context = getApplicationContext();
        executor.submit(new Runnable() {
            @Override
            public void run() {
                final UsageData.Result result = UsageData.query(context, r, UsageData.ALL);
                final Map<Integer, long[]> perApp = UsageData.perApp(context,
                        UsageData.rangeStart(r), System.currentTimeMillis());

                final Map<Integer, UsageData.Label> newLabels = new HashMap<>();
                for (Integer uid : perApp.keySet())
                    if (!labels.containsKey(uid))
                        newLabels.put(uid, UsageData.label(context, uid));

                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed)
                            return;
                        results.put(r, result);
                        apps.put(r, perApp);
                        labels.putAll(newLabels);
                        if (r == range)
                            render();
                    }
                });
            }
        });
    }

    private String fmt(long bytes) {
        return Formatter.formatShortFileSize(this, bytes);
    }

    private void render() {
        UsageData.Result r = results.get(range);
        if (r == null)
            return;

        chart.setData(r.wifi, r.mobile);
        UsageData.applyAxis(this, chart, r);
        tvPeriod.setText(UsageData.periodText(this, r));

        donut.setData(r.wifiTotal(), r.mobileTotal(),
                fmt(r.wifiTotal() + r.mobileTotal()), getString(R.string.usage_total));
        tvDown.setText(fmt(r.wifiRx + r.mobileRx));
        tvUp.setText(fmt(r.wifiTx + r.mobileTx));
        tvMobile.setText(fmt(r.mobileTotal()));
        tvWifi.setText(fmt(r.wifiTotal()));

        List<UsageData.Item> list = new ArrayList<>();
        Map<Integer, long[]> perApp = apps.get(range);
        if (perApp != null)
            for (Map.Entry<Integer, long[]> entry : perApp.entrySet()) {
                long[] v = entry.getValue();
                long wifi = v[0] + v[1];
                long mobile = v[2] + v[3];
                if (wifi + mobile <= 0)
                    continue;
                UsageData.Item item = new UsageData.Item();
                item.uid = entry.getKey();
                UsageData.Label label = labels.get(item.uid);
                item.name = (label == null ? "uid " + item.uid : label.name);
                item.icon = (label == null ? null : label.icon);
                item.wifi = wifi;
                item.mobile = mobile;
                list.add(item);
            }
        Collections.sort(list, new Comparator<UsageData.Item>() {
            @Override
            public int compare(UsageData.Item a, UsageData.Item b) {
                return Long.compare(b.total(), a.total());
            }
        });

        adapter.setMax(list.isEmpty() ? 1 : list.get(0).total());
        adapter.clear();
        adapter.addAll(list);
        adapter.notifyDataSetChanged();
        tvEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private class ItemAdapter extends ArrayAdapter<UsageData.Item> {
        private long max = 1;

        ItemAdapter(Context context) {
            super(context, 0);
        }

        void setMax(long max) {
            this.max = Math.max(1, max);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null)
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.usage_item, parent, false);
            UsageData.Item item = getItem(position);

            ImageView ivIcon = convertView.findViewById(R.id.ivIcon);
            TextView tvName = convertView.findViewById(R.id.tvName);
            TextView tvDetail = convertView.findViewById(R.id.tvDetail);
            TextView tvItemTotal = convertView.findViewById(R.id.tvItemTotal);
            ProgressBar pbShare = convertView.findViewById(R.id.pbShare);

            if (item.icon != null)
                ivIcon.setImageDrawable(item.icon);
            else
                ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
            tvName.setText(item.name);
            tvItemTotal.setText(fmt(item.total()));
            tvDetail.setText(getString(R.string.usage_wifi) + " " + fmt(item.wifi) +
                    "  |  " + getString(R.string.usage_mobile) + " " + fmt(item.mobile));
            pbShare.setMax(1000);
            pbShare.setProgress((int) (1000L * item.total() / max));
            return convertView;
        }
    }
}
