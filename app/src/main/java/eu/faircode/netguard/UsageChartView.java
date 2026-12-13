package eu.faircode.netguard;

/*
    Stacked bar chart (Wi-Fi + mobile) used by the NetShield usage screens.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

public class UsageChartView extends View {
    private long[] wifi = new long[0];
    private long[] mobile = new long[0];
    private String[] axisTexts = new String[0];
    private float[] axisPos = new float[0];

    private final float dp;
    private final Paint barWifi = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barMobile = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barEmpty = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    public UsageChartView(Context context) {
        this(context, null);
    }

    public UsageChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = context.getResources().getDisplayMetrics().density;
        barWifi.setColor(0xFF2DD4BF);
        barMobile.setColor(0xFF38BDF8);
        barEmpty.setColor(0xFF1E3A56);
        grid.setColor(0xFF1E3A56);
        grid.setStrokeWidth(1 * dp);
        text.setColor(0xFF94A3B8);
        text.setTextSize(11 * context.getResources().getDisplayMetrics().scaledDensity);
    }

    public void setData(long[] wifi, long[] mobile) {
        this.wifi = (wifi == null ? new long[0] : wifi);
        this.mobile = (mobile == null ? new long[0] : mobile);
        invalidate();
    }

    public void setAxis(String[] texts, float[] positions) {
        this.axisTexts = texts;
        this.axisPos = positions;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        float top = 6 * dp;
        float plotBottom = h - 22 * dp;
        float plotH = plotBottom - top;

        for (int k = 0; k < 4; k++) {
            float y = top + plotH * k / 3f;
            canvas.drawLine(0, y, w, y, grid);
        }

        int n = Math.min(wifi.length, mobile.length);
        if (n == 0)
            return;

        float slot = (float) w / n;
        float barW = Math.min(slot * 0.56f, 14 * dp);
        long max = 1;
        for (int i = 0; i < n; i++)
            max = Math.max(max, wifi[i] + mobile[i]);

        for (int i = 0; i < n; i++) {
            float cx = slot * i + slot / 2;
            long total = wifi[i] + mobile[i];
            if (total <= 0) {
                canvas.drawCircle(cx, plotBottom - 2.5f * dp, Math.min(barW / 2, 2.5f * dp), barEmpty);
                continue;
            }
            float totalH = Math.max(barW, plotH * total / max);
            float radius = barW / 2;

            rect.set(cx - barW / 2, plotBottom - totalH, cx + barW / 2, plotBottom);
            canvas.drawRoundRect(rect, radius, radius, barMobile);

            if (wifi[i] > 0) {
                float wifiH = Math.max(barW, totalH * wifi[i] / total);
                rect.set(cx - barW / 2, plotBottom - wifiH, cx + barW / 2, plotBottom);
                canvas.drawRoundRect(rect, radius, radius, barWifi);
            }
        }

        int count = Math.min(axisTexts.length, axisPos.length);
        for (int i = 0; i < count; i++) {
            float tw = text.measureText(axisTexts[i]);
            float x = slot * axisPos[i] - tw / 2;
            x = Math.max(0, Math.min(x, w - tw));
            canvas.drawText(axisTexts[i], x, h - 5 * dp, text);
        }
    }
}
