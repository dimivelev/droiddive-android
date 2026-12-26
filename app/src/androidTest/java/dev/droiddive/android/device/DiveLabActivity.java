package dev.droiddive.android.device;

import android.app.Activity;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

/**
 * A small app for the task model to operate. It is written in Java with only the Android framework,
 * because it runs in the test package's own process, where the libraries of the app under test,
 * including Kotlin's, do not exist.
 */
public class DiveLabActivity extends Activity {
    private TextView greeting;
    private TextView reports;
    private int sent;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        // Leaves the top free, where DroidDive's floating bar is.
        page.setPadding(dp(24), dp(230), dp(24), dp(24));

        EditText name = new EditText(this);
        name.setHint("Diver name");
        name.setSingleLine(true);
        greeting = label("No greeting yet");
        reports = label("Reports sent: 0");
        page.addView(name);
        page.addView(button("Say hello", v -> greeting.setText("Hello, " + name.getText())));
        page.addView(greeting);
        page.addView(button("Send report", v -> reports.setText("Reports sent: " + ++sent)));
        page.addView(reports);
        page.addView(button("Fish list", v -> showFish()));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            page.addView(button("Hide panels", v -> getWindow().setHideOverlayWindows(true)));
        }
        setContentView(page);
    }

    private void showFish() {
        String[] fish = new String[60];
        for (int i = 0; i < fish.length; i++) fish[i] = "Fish " + (i + 1);
        TextView chosen = label("Nothing chosen");
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, fish));
        list.setOnItemClickListener((parent, row, position, id) -> chosen.setText("Chosen: " + fish[position]));
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(24), dp(230), dp(24), dp(48));
        page.addView(chosen);
        page.addView(list);
        setContentView(page);
    }

    private TextView label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(18);
        return view;
    }

    private Button button(String text, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setOnClickListener(action);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
