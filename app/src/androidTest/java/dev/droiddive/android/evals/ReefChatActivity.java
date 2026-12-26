package dev.droiddive.android.evals;

import android.widget.EditText;
import android.widget.ImageButton;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class ReefChatActivity extends ReefActivity {
    @Override
    void home() throws JSONException {
        page("Chats", null);
        for (int i = 0; i < list("chats").length(); i++) {
            JSONObject chat = list("chats").getJSONObject(i);
            button(chat.getString("name"), () -> showChat(chat));
        }
    }

    private void showChat(JSONObject chat) throws JSONException {
        page(chat.getString("name"), this::home);
        JSONArray messages = chat.getJSONArray("messages");
        for (int i = 0; i < messages.length(); i++) {
            JSONObject message = messages.getJSONObject(i);
            label(message.getString("from") + ": " + message.getString("text"));
        }
        EditText text = field("Message", "");
        // Like in many chat apps, the send button is a picture without a word on it.
        ImageButton send = new ImageButton(this);
        send.setImageResource(android.R.drawable.ic_menu_send);
        send.setContentDescription("Send");
        send.setOnClickListener(v -> run(() -> {
            if (text.getText().toString().trim().isEmpty()) return;
            messages.put(new JSONObject().put("from", "You").put("text", text.getText().toString()));
            save();
            showChat(chat);
        }));
        add(send);
    }
}
