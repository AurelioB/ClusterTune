package com.aure.clustertune.testapps;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.widget.TextView;
import com.aure.clustertune.api.contract.ClusterTuneApi;
import org.json.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;

/**
 * API-only test client with its own UID. Exercises ClusterTune's first-use access approval through
 * the provider, and acts as a minimal Locale plugin host ("plugin_edit", "plugin_fire") so the
 * plugin path can be tested without Tasker. Never requests a clock change unless a plugin action
 * configured by the tester does.
 */
public final class ApiProbeActivity extends Activity {
    private static final Uri URI = Uri.parse(ClusterTuneApi.URI);
    private static final String PLUGIN_PACKAGE = ClusterTuneApi.PACKAGE;
    private static final String PLUGIN_EDIT = "com.aure.clustertune.plugin.PluginEditActivity";
    private static final String PLUGIN_FIRE = "com.aure.clustertune.plugin.PluginFireReceiver";
    private static final String ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING";
    private static final String ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING";
    private static final String EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE";
    private static final String EXTRA_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB";
    private static final String TASKER_COMPLETION_INTENT = "net.dinglisch.android.tasker.extras.COMPLETION_INTENT";
    private static final String TASKER_RESULT_CODE = "net.dinglisch.android.tasker.extras.RESULT_CODE";
    private static final String TASKER_VARIABLES = "net.dinglisch.android.tasker.extras.VARIABLES";
    private static final String PLUGIN_ARG_KEY = "com.aure.clustertune.plugin.ARG";
    private static final String PLUGIN_KEY_KEY = "com.aure.clustertune.plugin.KEY";
    private static final int EDIT_REQUEST = 7;

    private TextView text;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        text = new TextView(this);
        setContentView(text);
        String operation = getIntent().getStringExtra("operation");
        if (operation == null) operation = "call";
        switch (operation) {
            case "plugin_edit": editPlugin(); break;
            case "plugin_fire": firePlugin(); break;
            default: callOnWorker(operation); break;
        }
    }

    /** The first call from this app can wait for the user's answer, so it never runs on the main thread. */
    private void callOnWorker(String operation) {
        new Thread(() -> {
            JSONObject result = base(operation);
            try {
                ContentResolver resolver = getContentResolver();
                switch (operation) {
                    case "call":
                        Bundle reply = resolver.call(URI, ClusterTuneApi.Method.GET_API_INFO, null, null);
                        if (reply == null) throw new IllegalStateException("No API reply");
                        result.put("code", reply.getString(ClusterTuneApi.Result.CODE));
                        result.put("status", reply.getBoolean(ClusterTuneApi.Result.OK) ? "allowed" : reply.getString(ClusterTuneApi.Result.CODE));
                        if (reply.getBoolean(ClusterTuneApi.Result.OK)) result.put("data", new JSONObject(reply.getString(ClusterTuneApi.Result.DATA)));
                        break;
                    case "query": resolver.query(URI, null, null, null, null); break;
                    // ContentResolver suppresses remote MIME lookup exceptions and returns null.
                    case "getType":
                        String mime = resolver.getType(URI);
                        result.put("status", mime == null ? "no_data" : "unexpected_return");
                        break;
                    case "getStreamTypes": resolver.getStreamTypes(URI, "*/*"); break;
                    case "insert": resolver.insert(URI, new ContentValues()); break;
                    case "bulkInsert": resolver.bulkInsert(URI, new ContentValues[0]); break;
                    case "update": resolver.update(URI, new ContentValues(), null, null); break;
                    case "delete": resolver.delete(URI, null, null); break;
                    case "applyBatch": resolver.applyBatch(URI.getAuthority(), new ArrayList<ContentProviderOperation>()); break;
                    case "openFile": resolver.openFileDescriptor(URI, "r"); break;
                    case "openAssetFile": resolver.openAssetFileDescriptor(URI, "r"); break;
                    case "openTypedAssetFile": resolver.openTypedAssetFileDescriptor(URI, "*/*", null); break;
                    case "canonicalize": resolver.canonicalize(URI); break;
                    case "uncanonicalize": resolver.uncanonicalize(URI); break;
                    case "refresh": resolver.refresh(URI, null, null); break;
                    default: throw new IllegalArgumentException("Unknown test operation");
                }
                if (!result.has("status")) result.put("status", "unexpected_return");
            } catch (SecurityException denied) {
                put(result, "status", "denied");
                put(result, "message", denied.getMessage());
            } catch (UnsupportedOperationException unsupported) {
                put(result, "status", "unsupported");
            } catch (Exception failure) {
                put(result, "status", "failed");
                put(result, "message", failure.toString());
            }
            new Handler(Looper.getMainLooper()).post(() -> finish(result));
        }).start();
    }

    /** Opens ClusterTune's plugin editor for a result, as Tasker does, and keeps the returned settings. */
    private void editPlugin() {
        Intent edit = new Intent(ACTION_EDIT_SETTING).setClassName(PLUGIN_PACKAGE, PLUGIN_EDIT);
        Bundle saved = readSavedBundle();
        if (saved != null) edit.putExtra(EXTRA_BUNDLE, saved);
        startActivityForResult(edit, EDIT_REQUEST);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != EDIT_REQUEST) return;
        JSONObject result = base("plugin_edit");
        Bundle bundle = data == null ? null : data.getBundleExtra(EXTRA_BUNDLE);
        if (resultCode != RESULT_OK || bundle == null) {
            put(result, "status", "canceled");
        } else {
            put(result, "status", "saved");
            put(result, "blurb", data.getStringExtra(EXTRA_BLURB));
            put(result, "timeout", data.getIntExtra("net.dinglisch.android.tasker.extras.REQUESTED_TIMEOUT", -1));
            write("plugin-bundle.json", toJson(bundle).toString());
        }
        finish(result);
    }

    /**
     * Fires the saved action like a host: optional "arg" simulates Tasker's variable replacement and
     * "forge_key" sends a wrong key. The result arrives through the Tasker completion intent.
     */
    private void firePlugin() {
        JSONObject result = base("plugin_fire");
        Bundle bundle = readSavedBundle();
        if (bundle == null) {
            put(result, "status", "no_saved_action");
            finish(result);
            return;
        }
        String arg = getIntent().getStringExtra("arg");
        if (arg != null) bundle.putString(PLUGIN_ARG_KEY, arg);
        if (getIntent().getBooleanExtra("forge_key", false)) bundle.putString(PLUGIN_KEY_KEY, "forged");
        String doneAction = getPackageName() + ".PLUGIN_DONE";
        registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                unregisterReceiver(this);
                put(result, "status", "completed");
                put(result, "result_code", intent.getIntExtra(TASKER_RESULT_CODE, Integer.MIN_VALUE));
                Bundle variables = intent.getBundleExtra(TASKER_VARIABLES);
                put(result, "variables", variables == null ? null : toJson(variables));
                finish(result);
            }
        }, new IntentFilter(doneAction), Context.RECEIVER_EXPORTED);
        Intent completion = new Intent(doneAction).setPackage(getPackageName());
        sendBroadcast(new Intent(ACTION_FIRE_SETTING)
            .setClassName(PLUGIN_PACKAGE, PLUGIN_FIRE)
            .putExtra(EXTRA_BUNDLE, bundle)
            .putExtra(TASKER_COMPLETION_INTENT, completion.toUri(Intent.URI_INTENT_SCHEME)));
    }

    private JSONObject base(String operation) {
        JSONObject result = new JSONObject();
        put(result, "uid", Process.myUid());
        put(result, "operation", operation);
        return result;
    }

    private void finish(JSONObject result) {
        String output = result.toString();
        text.setText(output);
        write("api-probe.json", output);
    }

    private Bundle readSavedBundle() {
        File file = new File(getFilesDir(), "plugin-bundle.json");
        if (!file.exists()) return null;
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int read = input.read(bytes);
            JSONObject json = new JSONObject(new String(bytes, 0, read, StandardCharsets.UTF_8));
            Bundle bundle = new Bundle();
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                bundle.putString(key, json.getString(key));
            }
            return bundle;
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static JSONObject toJson(Bundle bundle) {
        JSONObject json = new JSONObject();
        for (String key : bundle.keySet()) put(json, key, String.valueOf(bundle.get(key)));
        return json;
    }

    private void write(String name, String content) {
        try (FileOutputStream file = new FileOutputStream(new File(getFilesDir(), name))) {
            file.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void put(JSONObject json, String key, Object value) {
        try {
            json.put(key, value == null ? JSONObject.NULL : value);
        } catch (Exception ignored) {
        }
    }
}
