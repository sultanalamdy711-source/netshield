package eu.faircode.netguard;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class ActivityDataUsage extends AppCompatActivity {
    private static class Item {
        int uid;
        String name;
        Drawable icon;
        long wifi, mobile;

        long total() {
            return wifi + mobile;
        }
    }

    private int range = UsageHelper.DAY;
    private int token = 0;
    private TextView tvTotal, tvSplit;
    private TextView[] tabs = new TextView[3];
    private View llPerm;
    private ListView lv;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.datausage);
        setTitle(R.string.usage_title);

        tvTotal = findViewById(R.id.tvTotal);
        tvSplit = findViewById(R.id.tvSplit);
        llPerm = findViewById(R.id.llPerm);
        lv = findViewById(R.id.lvUsage);
        tabs[0] = findViewById(R.id.tabDay);
        tabs[1] = findViewById(R.id.tabWeek);
        tabs[2] = findViewById(R.id.tabMonth);

        for (int i = 0; i < 3; i++) {
            final int r = i;
            tabs[i].setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    range = r;
                    load();
                }
            });
        }
        findViewById(R.id.btnGrant).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void load() {
        for (int i = 0; i < 3; i++)
            tabs[i].setBackgroundResource(i == range ? R.drawable.glass_tab_on : R.drawable.glass_tab_off);

        if (!UsageHelper.hasAccess(this)) {
            llPerm.setVisibility(View.VISIBLE);
            return;
        }
        llPerm.setVisibility(View.GONE);

        final int my = ++token;
        final int r = range;
        final Context context = getApplicationContext();
        executor.execute(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = context.getPackageManager();
                Map<Integer, Item> map = new HashMap<>();
                for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                    if (map.containsKey(ai.uid)) continue;
                    Item it = new Item();
                    it.uid = ai.uid;
                    it.name = String.valueOf(pm.getApplicationLabel(ai));
                    it.icon = pm.getApplicationIcon(ai);
                    it.wifi = UsageHelper.forUid(context, ai.uid, ConnectivityManager.TYPE_WIFI, r);
                    it.mobile = UsageHelper.forUid(context, ai.uid, ConnectivityManager.TYPE_MOBILE, r);
                    if (it.total() > 0) map.put(ai.uid, it);
                }
                final List<Item> items = new ArrayList<>(map.values());
                Collections.sort(items, (a, b) -> Long.compare(b.total(), a.total()));
                final long wifi = UsageHelper.forDevice(context, ConnectivityManager.TYPE_WIFI, r);
                final long mobile = UsageHelper.forDevice(context, ConnectivityManager.TYPE_MOBILE, r);

                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (my != token || isFinishing()) return;
                        tvTotal.setText(UsageHelper.format(wifi + mobile));
                        tvSplit.setText(getString(R.string.usage_wifi) + ": " + UsageHelper.format(wifi) +
                                "   |   " + getString(R.string.usage_mobile) + ": " + UsageHelper.format(mobile));
                        long max = items.isEmpty() ? 1 : Math.max(1, items.get(0).total());
                        lv.setAdapter(new UsageAdapter(ActivityDataUsage.this, items, max));
                    }
                });
            }
        });
    }

    private static class UsageAdapter extends ArrayAdapter<Item> {
        private final long max;

        UsageAdapter(Context c, List<Item> items, long max) {
            super(c, 0, items);
            this.max = max;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            if (convertView == null)
                convertView = LayoutInflater.from(getContext()).inflate(R.layout.datausage_row, parent, false);
            Item it = getItem(position);
            ((ImageView) convertView.findViewById(R.id.ivIcon)).setImageDrawable(it.icon);
            ((TextView) convertView.findViewById(R.id.tvName)).setText(it.name);
            ((TextView) convertView.findViewById(R.id.tvAmount)).setText(UsageHelper.format(it.total()));
            ((TextView) convertView.findViewById(R.id.tvDetail)).setText(
                    getContext().getString(R.string.usage_wifi) + " " + UsageHelper.format(it.wifi) + "  •  " +
                            getContext().getString(R.string.usage_mobile) + " " + UsageHelper.format(it.mobile));
            ((ProgressBar) convertView.findViewById(R.id.pbUsage)).setProgress((int) (it.total() * 1000 / max));
            return convertView;
        }
    }
}
