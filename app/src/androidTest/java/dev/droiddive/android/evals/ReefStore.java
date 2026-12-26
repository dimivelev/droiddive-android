package dev.droiddive.android.evals;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Everything the practice apps know, as one JSON object. The evals set it before a trial and read it
 * afterwards, so they score what really changed and not what the screen or the task model says.
 */
public class ReefStore extends ContentProvider {
    private static JSONObject state;

    static synchronized JSONObject state(Context context) {
        if (state == null) {
            try {
                state = new JSONObject(context.getSharedPreferences("reef", Context.MODE_PRIVATE).getString("state", "{}"));
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
        }
        return state;
    }

    static synchronized void save(Context context) {
        context.getSharedPreferences("reef", Context.MODE_PRIVATE).edit().putString("state", state.toString()).commit();
    }

    @Override
    public Bundle call(String method, String argument, Bundle extras) {
        if (method.equals("reset")) {
            synchronized (ReefStore.class) {
                try {
                    state = new JSONObject(argument);
                } catch (JSONException e) {
                    throw new IllegalArgumentException(e);
                }
                save(getContext());
            }
        }
        Bundle result = new Bundle();
        result.putString("state", state(getContext()).toString());
        return result;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] columns, String where, String[] values, String order) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String where, String[] values) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String where, String[] args) {
        return 0;
    }
}
