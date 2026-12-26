package dev.droiddive.android.evals;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Base of the practice apps. Java and the Android framework only: they run in the test package's own
 * process, where the libraries of the app under test, including Kotlin's, do not exist.
 */
abstract class ReefActivity extends Activity {
    interface Content {
        void fill() throws JSONException;
    }

    private LinearLayout page;
    private Content parent;

    abstract void home() throws JSONException;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        run(this::home);
    }

    @Override
    public void onBackPressed() {
        if (parent == null) {
            super.onBackPressed();
        } else {
            run(parent);
        }
    }

    /** Starts an empty page. {@code back} is the page before it, or null on the first one. */
    void page(String title, Content back) {
        parent = back;
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(page);
        FrameLayout inner = new FrameLayout(this);
        // Leaves the top free, where DroidDive's floating bar is.
        inner.setPadding(dp(24), dp(200), dp(24), dp(8));
        inner.addView(scroll);
        FrameLayout outer = new FrameLayout(this);
        // Keeps the page above the keyboard and clear of the system bars.
        outer.setFitsSystemWindows(true);
        outer.addView(inner);
        setContentView(outer);
        label(title).setTextSize(24);
        if (back != null) button("Back", back);
    }

    TextView label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(17);
        view.setPadding(0, dp(6), 0, dp(6));
        page.addView(view);
        return view;
    }

    Button button(String text, Content action) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setOnClickListener(v -> run(action));
        page.addView(view);
        return view;
    }

    EditText field(String hint, String text) {
        EditText view = new EditText(this);
        view.setHint(hint);
        view.setText(text);
        page.addView(view, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    void add(View view) {
        page.addView(view);
    }

    JSONArray list(String name) throws JSONException {
        return ReefStore.state(this).getJSONArray(name);
    }

    JSONObject object(String name) throws JSONException {
        return ReefStore.state(this).getJSONObject(name);
    }

    void save() {
        ReefStore.save(this);
    }

    void run(Content action) {
        try {
            action.fill();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
