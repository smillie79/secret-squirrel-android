package au.com.whiterabbit.secretsquirrels.mlsdev.transparency;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.EnumMap;
import java.util.Map;

/** Short, accessible Transparency lab screen. No legal wall and no compulsory scrolling
 * is required to reach any feature's information or enable button. */
public final class TransparencyActivity extends Activity {
    /** Package-visible state for instrumentation assertions; not exported. */
    AlertDialog lastDialog;
    String lastDialogText;
    private Transparency.EnableGate gate;
    private SharedPreferences prefs;
    private final Map<Transparency.Feature,Button> enableButtons =
        new EnumMap<>(Transparency.Feature.class);

    private int px(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prefs = getPreferences(MODE_PRIVATE);
        gate = new Transparency.EnableGate(Transparency.InstalledBuild.TOR_LAB);
        for (Transparency.Disclosure disclosure : Transparency.all(
                Transparency.InstalledBuild.TOR_LAB)) {
            if (disclosure.enablingAvailable()
                && prefs.getBoolean("enabled_" + disclosure.feature.name(), false)) {
                gate.confirmEnable(disclosure.feature, true, true);
            }
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xff111b29);
        scroll.setFillViewport(true);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(px(20), px(18), px(20), px(24));
        scroll.addView(col);
        setContentView(scroll);

        TextView title = new TextView(this);
        title.setText("Safety & privacy");
        title.setTextSize(26);
        title.setTextColor(0xfff3f4f6);
        col.addView(title);

        TextView intro = new TextView(this);
        intro.setText("Short disclosures for this lab build. Tap Info at any time. "
            + "Nothing is enabled until you confirm its disclosure.");
        intro.setTextSize(16);
        intro.setTextColor(0xffd1d5db);
        intro.setPadding(0, px(6), 0, px(12));
        col.addView(intro);

        for (Transparency.Disclosure disclosure : Transparency.all(
                Transparency.InstalledBuild.TOR_LAB)) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setMinimumHeight(px(56));
            row.setPadding(0, px(4), 0, px(4));
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
            row.setLayoutParams(rowParams);

            TextView label = new TextView(this);
            label.setText(disclosure.label);
            label.setTextSize(18);
            label.setTextColor(0xfff3f4f6);
            label.setGravity(android.view.Gravity.CENTER_VERTICAL);
            label.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            row.addView(label);

            Button info = new Button(this);
            info.setText("Info");
            info.setAllCaps(false);
            info.setTextSize(16);
            info.setMinHeight(px(52));
            info.setMinimumHeight(px(52));
            info.setContentDescription("Safety information for " + disclosure.label);
            info.setTag("info:" + disclosure.feature.name());
            info.setOnClickListener(v -> showInfo(disclosure));
            row.addView(info);

            Button enable = new Button(this);
            boolean on = gate.isEnabled(disclosure.feature);
            enable.setText(on ? "Enabled" : "Enable");
            enable.setAllCaps(false);
            enable.setTextSize(16);
            enable.setMinHeight(px(52));
            enable.setMinimumHeight(px(52));
            enable.setContentDescription((on ? "Enabled " : "Enable ")
                + disclosure.label);
            enable.setTag("enable:" + disclosure.feature.name());
            enable.setEnabled(!on && disclosure.enablingAvailable());
            enable.setOnClickListener(v -> showEnable(disclosure));
            if (!disclosure.enablingAvailable()) {
                enable.setAlpha(0.5f);
            }
            row.addView(enable);
            enableButtons.put(disclosure.feature, enable);
            col.addView(row);
        }
        TextView footer = new TextView(this);
        footer.setText(Transparency.ENGINEERING_REQUIREMENT);
        footer.setTextSize(14);
        footer.setTextColor(0xff9ca3af);
        footer.setPadding(0, px(12), 0, 0);
        col.addView(footer);
    }

    private void dismissLast() {
        if (lastDialog != null) {
            try { lastDialog.dismiss(); } catch (RuntimeException ignored) {}
            lastDialog = null;
        }
    }

    private void showInfo(Transparency.Disclosure disclosure) {
        dismissLast();
        lastDialogText = disclosure.dialogText();
        lastDialog = new AlertDialog.Builder(this)
            .setTitle(disclosure.label)
            .setMessage(lastDialogText)
            .setPositiveButton("Close", null)
            .show();
    }

    private void showEnable(Transparency.Disclosure disclosure) {
        dismissLast();
        if (!disclosure.enablingAvailable()) {
            showInfo(disclosure);
            return;
        }
        lastDialogText = disclosure.dialogText();
        lastDialog = new AlertDialog.Builder(this)
            .setTitle(disclosure.label)
            .setMessage(lastDialogText)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("I understand - enable", (dialog, which) -> {
                if (gate.confirmEnable(disclosure.feature, true, true)) {
                    prefs.edit().putBoolean("enabled_" + disclosure.feature.name(), true)
                        .apply();
                    Button button = enableButtons.get(disclosure.feature);
                    if (button != null) {
                        button.setText("Enabled");
                        button.setContentDescription("Enabled " + disclosure.label);
                        button.setEnabled(false);
                    }
                }
            })
            .show();
    }

    boolean isFeatureEnabled(Transparency.Feature feature) {
        return gate.isEnabled(feature);
    }

    @Override protected void onDestroy() {
        dismissLast();
        super.onDestroy();
    }
}
