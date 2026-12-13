package eu.faircode.netguard;

/*
    Donut ring (Wi-Fi vs mobile share) with the total in the middle.
    Part of the NetGuard fork, licensed under GPLv3 like the original.
*/

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

public class UsageDonutView extends View {
    private long wifi = 0;
    private long mobile = 0;
    private String center = "";
    private String label = "";

    private final float dp;
    private final float sp;
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcWifi = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcMobile = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textBig = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();

    public UsageDonutView(Context context) {
        this(context, null);
    }

    public UsageDonutView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = context.getResources().getDisplayMetrics().density;
        sp = context.getResources().getDisplayMetrics().scaledDensity;

        for (Paint p : new Paint[]{track, arcWifi, arcMobile}) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(10 * dp);
        }
        track.setColor(0xFF1E3A56);
        arcWifi.setColor(0xFF2DD4BF);
        arcMobile.setColor(0xFF38BDF8);

        textBig.setColor(0xFFF1F5F9);
        textBig.setTextSize(19 * sp);
        textBig.setFakeBoldText(true);
        textBig.setTextAlign(Paint.Align.CENTER);

        textSmall.setColor(0xFF94A3B8);
        textSmall.setTextSize(12 * sp);
        textSmall.setTextAlign(Paint.Align.CENTER);
    }

    public void setData(long wifi, long mobile, String center, String label) {
        this.wifi = Math.max(0, wifi);
        this.mobile = Math.max(0, mobile);
        this.center = center;
        this.label = label;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        float stroke = 10 * dp;
        float left = (getWidth() - size) / 2 + stroke / 2;
        float top = (getHeight() - size) / 2 + stroke / 2;
        oval.set(left, top, left + size - stroke, top + size - stroke);

        canvas.drawArc(oval, 0, 360, false, track);

        long total = wifi + mobile;
        if (total > 0) {
            float gap = (wifi > 0 && mobile > 0) ? 5f : 0f;
            float sweepWifi = 360f * wifi / total;
            float sweepMobile = 360f * mobile / total;
            if (wifi > 0)
                canvas.drawArc(oval, -90 + gap / 2, Math.max(1f, sweepWifi - gap), false, arcWifi);
            if (mobile > 0)
                canvas.drawArc(oval, -90 + sweepWifi + gap / 2, Math.max(1f, sweepMobile - gap), false, arcMobile);
        }

        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float inner = size - 2 * stroke - 12 * dp;

        textBig.setTextSize(19 * sp);
        float tw = textBig.measureText(center);
        if (tw > inner)
            textBig.setTextSize(19 * sp * inner / tw);

        canvas.drawText(center, cx, cy + 2 * dp, textBig);
        canvas.drawText(label, cx, cy + 20 * dp, textSmall);
    }
}
