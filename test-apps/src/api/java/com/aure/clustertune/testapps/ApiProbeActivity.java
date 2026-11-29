package com.aure.clustertune.testapps;

import android.app.Activity;
import android.content.ContentProviderOperation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.widget.TextView;
import com.aure.clustertune.api.contract.ClusterTuneApi;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

/** API-only test flavor. Probes discovery and unsupported methods; never requests a clock change. */
public final class ApiProbeActivity extends Activity {
    private static final Uri URI = Uri.parse(ClusterTuneApi.URI);
    private static final String PERMISSION = ClusterTuneApi.PERMISSION_CONTROL_PROFILES;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (getIntent().getBooleanExtra("request_permission", false)
                && checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{PERMISSION}, 42);
            return;
        }
        runProbe();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(code, permissions, grants);
        if (code == 42) runProbe();
    }

    private void runProbe() {
        String operation = getIntent().getStringExtra("operation");
        if (operation == null) operation = "call";
        TextView text = new TextView(this);
        setContentView(text);
        JSONObject result = new JSONObject();
        try {
            result.put("uid", Process.myUid());
            result.put("operation", operation);
            ContentResolver resolver = getContentResolver();
            switch (operation) {
                case "call":
                    Bundle reply = resolver.call(URI, ClusterTuneApi.Method.GET_API_INFO, null, null);
                    if (reply == null || !reply.getBoolean(ClusterTuneApi.Result.OK)) throw new IllegalStateException("Invalid API reply");
                    result.put("data", new JSONObject(reply.getString(ClusterTuneApi.Result.DATA)));
                    result.put("status", "allowed");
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
            try { result.put("status", "denied"); result.put("message", denied.getMessage()); } catch (Exception ignored) { }
        } catch (UnsupportedOperationException unsupported) {
            try { result.put("status", "unsupported"); } catch (Exception ignored) { }
        } catch (Exception failure) {
            try { result.put("status", "failed"); result.put("message", failure.toString()); } catch (Exception ignored) { }
        }
        String output = result.toString();
        text.setText(output);
        try (FileOutputStream file = new FileOutputStream(new File(getFilesDir(), "api-probe.json"))) {
            file.write(output.getBytes(StandardCharsets.UTF_8));
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }
}
