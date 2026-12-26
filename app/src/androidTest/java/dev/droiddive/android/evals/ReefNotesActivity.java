package dev.droiddive.android.evals;

import android.app.AlertDialog;
import android.widget.EditText;
import org.json.JSONException;
import org.json.JSONObject;

public class ReefNotesActivity extends ReefActivity {
    @Override
    void home() throws JSONException {
        showNotes("");
    }

    private void showNotes(String search) throws JSONException {
        page("Notes", search.isEmpty() ? null : () -> showNotes(""));
        button("New note", () -> showNote(-1));
        EditText words = field("Search notes", search);
        words.setSingleLine(true);
        button("Search", () -> showNotes(words.getText().toString().trim()));
        for (int i = 0; i < list("notes").length(); i++) {
            int index = i;
            String title = list("notes").getJSONObject(i).getString("title");
            if (title.toLowerCase().contains(search.toLowerCase())) button(title, () -> showNote(index));
        }
    }

    /** {@code index} is -1 for a new note. */
    private void showNote(int index) throws JSONException {
        JSONObject note = index < 0 ? new JSONObject().put("title", "").put("body", "") : list("notes").getJSONObject(index);
        page(index < 0 ? "New note" : "Edit note", this::home);
        EditText title = field("Title", note.getString("title"));
        title.setSingleLine(true);
        EditText body = field("Text", note.getString("body"));
        button("Save", () -> {
            note.put("title", title.getText().toString()).put("body", body.getText().toString());
            if (index < 0) list("notes").put(note);
            save();
            home();
        });
        if (index >= 0) {
            button("Delete", () ->
                new AlertDialog.Builder(this)
                    .setMessage("Delete \"" + note.getString("title") + "\"?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Delete", (dialog, which) -> run(() -> {
                        list("notes").remove(index);
                        save();
                        home();
                    }))
                    .show());
        }
    }
}
