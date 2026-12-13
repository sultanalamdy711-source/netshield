package eu.faircode.netguard;

/*
    Per-app data usage details: chart, totals, firewall switches and app info.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.Log;
import android.view.MenuItem;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ActivityUsageApp extends AppCompatActivity {
    private static final String TAG = "NetGuard.UsageApp";

    static final String EXTRA_UID = "uid";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_RANGE = "range";

    private static final int NET_ALL = 0;
    private static final int NET_WIFI = 1;
    private static final int NET_MOBILE = 2;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<Integer, UsageData.Result> results = new HashMap<>();

    private int uid;
    private int range;
    private int net = NET_ALL;
    private String packageName;
    private Rule rule = null;
    private boolean destroyed = false;

    private UsageChartView chart;
    private UsageDonutView donut;
    private TextView tvPeriod;
    private TextView tvDown;
    private TextView tvUp;
    private TextView tvMobile;
    private TextView tvWifi;
    private TextView tvFirewallStatus;
    private SwitchCompat swWifi;
    private SwitchCompat swMobile;
    private View cardFirewall;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Util.setTheme(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.usage_app);

        uid = getIntent().getIntExtra(EXTRA_UID, -1);
        range = getIntent().getIntExtra(EXTRA_RANGE, UsageData.RANGE_DAY);
        String name = getIntent().getStringExtra(EXTRA_NAME);

        getSupportActionBar().setTitle(name == null ? getString(R.string.usage_title) : name);
        getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        UsageData.Label label = UsageData.label(this, uid);
        packageName = label.packageName;

        ImageView ivIcon = findViewById(R.id.ivIcon);
        TextView tvAppName = findViewById(R.id.tvAppName);
        if (label.icon != null)
            ivIcon.setImageDrawable(label.icon);
        else
            ivIcon.setImageResource(android.R.drawable.sym_def_app_icon);
        tvAppName.setText(name == null ? label.name : name);

        chart = findViewById(R.id.chart);
        donut = findViewById(R.id.donut);
        tvPeriod = findViewById(R.id.tvPeriod);
        tvDown = findViewById(R.id.tvDown);
        tvUp = findViewById(R.id.tvUp);
        tvMobile = findViewById(R.id.tvMobile);
        tvWifi = findViewById(R.id.tvWifi);
        cardFirewall = findViewById(R.id.cardFirewall);
        tvFirewallStatus = findViewById(R.id.tvFirewallStatus);
        swWifi = findViewById(R.id.swWifi);
        swMobile = findViewById(R.id.swMobile);

        RadioGroup rgRange = findViewById(R.id.rgRange);
        RadioGroup rgNet = findViewById(R.id.rgNet);
        rgRange.check(range == UsageData.RANGE_WEEK ? R.id.rbWeek :
                (range == UsageData.RANGE_MONTH ? R.id.rbMonth : R.id.rbDay));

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

        rgNet.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (checkedId == R.id.rbNetWifi)
                    net = NET_WIFI;
                else if (checkedId == R.id.rbNetMobile)
                    net = NET_MOBILE;
                else
                    net = NET_ALL;
                render();
            }
        });

        View cardInfo = findViewById(R.id.cardInfo);
        if (packageName == null)
            cardInfo.setVisibility(View.GONE);
        else
            cardInfo.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    try {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + packageName)));
                    } catch (Throwable ex) {
                        Log.w(TAG, ex.toString());
                    }
                }
            });

        bindDates();
        cardFirewall.setVisibility(View.GONE);
        request(range);
        loadRule();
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

    private String fmt(long bytes) {
        return Formatter.formatShortFileSize(this, bytes);
    }

    private void bindDates() {
        View cardDates = findViewById(R.id.cardDates);
        TextView tvInstalled = findViewById(R.id.tvInstalled);
        TextView tvUpdated = findViewById(R.id.tvUpdated);
        if (packageName == null) {
            cardDates.setVisibility(View.GONE);
            return;
        }
        try {
            PackageInfo info = getPackageManager().getPackageInfo(packageName, 0);
            java.text.DateFormat df = DateFormat.getMediumDateFormat(this);
            tvInstalled.setText(df.format(new Date(info.firstInstallTime)));
            tvUpdated.setText(df.format(new Date(info.lastUpdateTime)));
        } catch (PackageManager.NameNotFoundException ex) {
            cardDates.setVisibility(View.GONE);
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
                final UsageData.Result result = UsageData.query(context, r, uid);
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed)
                            return;
                        results.put(r, result);
                        if (r == range)
                            render();
                    }
                });
            }
        });
    }

    private void render() {
        UsageData.Result r = results.get(range);
        if (r == null)
            return;

        int n = r.wifi.length;
        long[] w = (net == NET_MOBILE ? new long[n] : r.wifi);
        long[] m = (net == NET_WIFI ? new long[n] : r.mobile);
        long wifiTotal = (net == NET_MOBILE ? 0 : r.wifiTotal());
        long mobileTotal = (net == NET_WIFI ? 0 : r.mobileTotal());
        long rx = (net == NET_MOBILE ? 0 : r.wifiRx) + (net == NET_WIFI ? 0 : r.mobileRx);
        long tx = (net == NET_MOBILE ? 0 : r.wifiTx) + (net == NET_WIFI ? 0 : r.mobileTx);

        chart.setData(w, m);
        UsageData.applyAxis(this, chart, r);
        tvPeriod.setText(UsageData.periodText(this, r));

        donut.setData(wifiTotal, mobileTotal, fmt(wifiTotal + mobileTotal), getString(R.string.usage_total));
        tvDown.setText(fmt(rx));
        tvUp.setText(fmt(tx));
        tvMobile.setText(fmt(mobileTotal));
        tvWifi.setText(fmt(wifiTotal));
    }

    // Firewall -----------------------------------------------------------

    private void loadRule() {
        final Context context = getApplicationContext();
        executor.submit(new Runnable() {
            @Override
            public void run() {
                Rule found = null;
                try {
                    for (Rule candidate : Rule.getRules(true, context))
                        if (candidate.uid == uid) {
                            found = candidate;
                            break;
                        }
                } catch (Throwable ex) {
                    Log.e(TAG, ex.toString());
                }
                final Rule result = found;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (destroyed)
                            return;
                        rule = result;
                        bindFirewall();
                    }
                });
            }
        });
    }

    private void bindFirewall() {
        if (rule == null) {
            cardFirewall.setVisibility(View.GONE);
            return;
        }
        cardFirewall.setVisibility(View.VISIBLE);

        swWifi.setOnCheckedChangeListener(null);
        swMobile.setOnCheckedChangeListener(null);
        swWifi.setChecked(rule.wifi_blocked);
        swMobile.setChecked(rule.other_blocked);
        swWifi.setEnabled(rule.apply);
        swMobile.setEnabled(rule.apply);
        updateFirewallStatus();

        CompoundButton.OnCheckedChangeListener listener = new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton button, boolean isChecked) {
                if (rule == null)
                    return;
                rule.wifi_blocked = swWifi.isChecked();
                rule.other_blocked = swMobile.isChecked();
                saveRule();
                updateFirewallStatus();
            }
        };
        swWifi.setOnCheckedChangeListener(listener);
        swMobile.setOnCheckedChangeListener(listener);
    }

    private void updateFirewallStatus() {
        boolean wifi = swWifi.isChecked();
        boolean mobile = swMobile.isChecked();
        tvFirewallStatus.setText(wifi && mobile ? R.string.usage_fw_blocked :
                (!wifi && !mobile ? R.string.usage_fw_allowed : R.string.usage_fw_partial));
    }

    private void saveRule() {
        SharedPreferences wifi = getSharedPreferences("wifi", Context.MODE_PRIVATE);
        SharedPreferences other = getSharedPreferences("other", Context.MODE_PRIVATE);

        java.util.List<String> packages = new java.util.ArrayList<>();
        packages.add(rule.packageName);
        if (rule.related != null)
            for (String pkg : rule.related)
                if (!packages.contains(pkg))
                    packages.add(pkg);

        for (String pkg : packages) {
            wifi.edit().putBoolean(pkg, rule.wifi_blocked).apply();
            other.edit().putBoolean(pkg, rule.other_blocked).apply();
        }
        ServiceSinkhole.reload("rule changed", this, false);
    }
}
