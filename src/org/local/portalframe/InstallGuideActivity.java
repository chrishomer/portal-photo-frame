package org.local.portalframe;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Shown before Android's "install update?" screen. On the Portal that screen draws its text
 * white on white, leaving its Install button invisible in the bottom-right corner, and Android
 * hides other apps' windows while it's open, so the pointer has to come first.
 */
public class InstallGuideActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Boolean checker = Updater.metaCheckerOn(this);
        boolean blocked = checker != null && checker;
        String name = Updater.readyName(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF15171C);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(96, 120, 96, 0);

        TextView title = text(blocked ? "This update can't install here" : "Update to version " + name, 52, Color.WHITE);
        TextView body = text(blocked
                ? "Meta's app checker on this Portal blocks app updates. Install it from a computer over USB."
                : "On the next screen, tap  INSTALL  in the bottom-right corner.\nThe words may be hard to see. Just tap the corner where the arrow points.",
                32, 0xFFD0D4DC);
        body.setPadding(0, 40, 0, 56);
        col.addView(title);
        col.addView(body);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER);
        if (!blocked) {
            Button go = button("Continue", 0xFF1A73E8);
            go.setOnClickListener(v -> { Updater.installNow(this); finish(); });
            buttons.addView(go);
        }
        Button close = button(blocked ? "Close" : "Not now", 0xFF3A3F4A);
        close.setOnClickListener(v -> finish());
        buttons.addView(close);
        col.addView(buttons);
        root.addView(col, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        if (!blocked) {
            LinearLayout hint = new LinearLayout(this);
            hint.setGravity(Gravity.CENTER_VERTICAL);
            hint.addView(text("Next screen: tap here", 44, 0xFFFFD54F));
            hint.addView(text("↘", 150, 0xFFFFD54F));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, 20, 0);
            root.addView(hint, lp);
        }
        setContentView(root);
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private Button button(String s, int color) {
        Button btn = new Button(this);
        btn.setText(s);
        btn.setTextSize(30);
        btn.setTextColor(Color.WHITE);
        btn.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(48);
        btn.setBackground(bg);
        btn.setPadding(72, 28, 72, 28);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMargins(24, 0, 24, 0);
        btn.setLayoutParams(lp);
        btn.setVisibility(View.VISIBLE);
        return btn;
    }
}
