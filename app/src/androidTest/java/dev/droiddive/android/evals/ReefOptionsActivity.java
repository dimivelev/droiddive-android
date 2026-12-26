package dev.droiddive.android.evals;

import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Switch;
import java.util.Arrays;
import java.util.List;
import org.json.JSONException;

public class ReefOptionsActivity extends ReefActivity {
    private static final List<String> SIZES = Arrays.asList("Small", "Medium", "Large", "Huge");

    @Override
    void home() throws JSONException {
        page("Options", null);
        button("Display", () -> {
            page("Display", this::home);
            option("Dark mode");
            option("Keep screen on");
            label("Text size");
            Spinner sizes = new Spinner(this);
            sizes.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, SIZES));
            sizes.setSelection(SIZES.indexOf(object("options").getString("Text size")));
            sizes.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override
                public void onItemSelected(AdapterView<?> list, View row, int position, long id) {
                    set("Text size", SIZES.get(position));
                }

                @Override
                public void onNothingSelected(AdapterView<?> list) {}
            });
            add(sizes);
        });
        button("Notifications", () -> {
            page("Notifications", this::home);
            for (String name : new String[] {"Messages", "Offers", "Weather", "News"}) option(name);
        });
    }

    private void option(String name) throws JSONException {
        Switch view = new Switch(this);
        view.setText(name);
        view.setTextSize(17);
        view.setMinHeight(dp(48));
        view.setChecked(object("options").getBoolean(name));
        view.setOnCheckedChangeListener((button, on) -> set(name, on));
        add(view);
    }

    private void set(String name, Object value) {
        run(() -> object("options").put(name, value));
        save();
    }
}
