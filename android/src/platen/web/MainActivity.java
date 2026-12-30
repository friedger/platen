package platen.web;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Menu;
import android.view.MenuItem;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;

import org.json.JSONObject;

/**
 * Shows the platen site and connects its scan page to the barcode scanner of
 * a Zebra device. DataWedge is controlled with broadcasts and answers with
 * broadcasts, neither of which a page in Chrome can send or receive.
 */
public class MainActivity extends Activity {
    private static final String DATAWEDGE = "com.symbol.datawedge";
    private static final String API = DATAWEDGE + ".api.";
    private static final String SCAN_ACTION = "platen.web.SCAN";
    private static final String PROFILE = "Platen";

    private WebView web;
    private SharedPreferences prefs;

    private final BroadcastReceiver scans = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String code = intent.getStringExtra(DATAWEDGE + ".data_string");
            if (code == null || code.trim().isEmpty()) return;
            // the scan page has a handler; elsewhere type into the focused field
            web.evaluateJavascript("(function (code) {"
                    + "if (window.onPlatenScan) onPlatenScan(code);"
                    + "else document.execCommand('insertText', false, code);"
                    + "})(" + JSONObject.quote(code.trim()) + ")", null);
        }
    };

    /** What the pages see as window.PlatenScanner. */
    private class Scanner {
        @JavascriptInterface
        public void startScan() {
            trigger("START_SCANNING");
        }

        @JavascriptInterface
        public void stopScan() {
            trigger("STOP_SCANNING");
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getPreferences(MODE_PRIVATE);

        web = new WebView(this);
        setContentView(web);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true); // the scan mode is kept there
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE); // never an old page after a deploy
        web.setWebChromeClient(new WebChromeClient()); // alert() and confirm()
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri target = request.getUrl();
                if (isServer(target)) return false;
                // other sites belong in the browser, not next to the scanner
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, target));
                } catch (ActivityNotFoundException e) { /* nothing can open it */ }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) askServer("Nicht erreichbar: " + error.getDescription());
            }
        });

        if (hasDataWedge()) {
            web.addJavascriptInterface(new Scanner(), "PlatenScanner");
            setUpProfile();
        }
        if (server() == null) askServer(null);
        else open("/scan/");
    }

    @Override
    protected void onResume() {
        super.onResume();
        IntentFilter filter = new IntentFilter(SCAN_ACTION);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(scans, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(scans, filter);
    }

    @Override
    protected void onPause() {
        unregisterReceiver(scans);
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.server || server() == null) askServer(null);
        else if (id == R.id.scan) open("/scan/");
        else if (id == R.id.home) open("/");
        else if (id == R.id.reload) web.reload();
        return true;
    }

    // --- server ---

    private String server() {
        return prefs.getString("server", null);
    }

    private boolean isServer(Uri uri) {
        return server() != null && Uri.parse(server()).getAuthority().equals(uri.getAuthority());
    }

    private void open(String path) {
        web.loadUrl(server() + path);
    }

    private void askServer(String problem) {
        if (isFinishing()) return;
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine();
        input.setText(server() == null ? "http://" : server());
        input.setSelection(input.length());
        new AlertDialog.Builder(this)
                .setTitle("Server-Adresse")
                .setMessage((problem == null ? "" : problem + "\n\n")
                        + "IP-Adresse und Port, z. B. http://192.168.1.20:8080\n"
                        + "Namen mit .local kennen ältere Geräte nicht.")
                .setView(input)
                .setPositiveButton("Verbinden", (dialog, which) -> {
                    String address = input.getText().toString().trim().replaceAll("/+$", "");
                    if (!address.contains("://")) address = "http://" + address;
                    if (Uri.parse(address).getHost() == null || Uri.parse(address).getHost().isEmpty()) {
                        askServer("Das ist keine gültige Adresse.");
                        return;
                    }
                    prefs.edit().putString("server", address).apply();
                    open("/scan/");
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    // --- DataWedge ---

    private boolean hasDataWedge() {
        try {
            getPackageManager().getPackageInfo(DATAWEDGE, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void trigger(String command) {
        sendBroadcast(new Intent(API + "ACTION").putExtra(API + "SOFT_SCAN_TRIGGER", command));
    }

    /**
     * A DataWedge profile for this app: scans arrive as a broadcast and are
     * not typed as well, or every scan would be booked twice. One plugin per
     * call, because older DataWedge versions do not take several at once.
     */
    private void setUpProfile() {
        Bundle barcode = new Bundle();
        barcode.putString("scanner_input_enabled", "true");
        barcode.putString("scanner_selection", "auto");
        configure("BARCODE", barcode);

        Bundle intent = new Bundle();
        intent.putString("intent_output_enabled", "true");
        intent.putString("intent_action", SCAN_ACTION);
        intent.putString("intent_delivery", "2"); // broadcast
        configure("INTENT", intent);

        Bundle keystroke = new Bundle();
        keystroke.putString("keystroke_output_enabled", "false");
        configure("KEYSTROKE", keystroke);
    }

    private void configure(String plugin, Bundle params) {
        Bundle config = new Bundle();
        config.putString("PLUGIN_NAME", plugin);
        config.putString("RESET_CONFIG", "false"); // keep what was set by hand
        config.putBundle("PARAM_LIST", params);

        Bundle app = new Bundle();
        app.putString("PACKAGE_NAME", getPackageName());
        app.putStringArray("ACTIVITY_LIST", new String[] {"*"});

        Bundle profile = new Bundle();
        profile.putString("PROFILE_NAME", PROFILE);
        profile.putString("PROFILE_ENABLED", "true");
        profile.putString("CONFIG_MODE", "CREATE_IF_NOT_EXIST");
        profile.putParcelableArray("APP_LIST", new Bundle[] {app});
        profile.putBundle("PLUGIN_CONFIG", config);
        sendBroadcast(new Intent(API + "ACTION").putExtra(API + "SET_CONFIG", profile));
    }
}
