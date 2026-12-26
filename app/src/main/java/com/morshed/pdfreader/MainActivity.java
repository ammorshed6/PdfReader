package com.morshed.pdfreader;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private static final int PICK = 1;
    private WebView web;
    private SharedPreferences prefs;
    // PdfRenderer is not thread safe, so all PDF work runs on this one thread
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private PdfRenderer renderer;
    private ParcelFileDescriptor file;
    private String current;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("reader", MODE_PRIVATE);
        web = new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
    }

    class Bridge {
        @JavascriptInterface
        public void ready() {
            String last = prefs.getString("last", null);
            if (last != null) open(Uri.parse(last));
        }

        @JavascriptInterface
        public void pick() {
            runOnUiThread(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/pdf");
                startActivityForResult(i, PICK);
            });
        }

        @JavascriptInterface
        public void render(int page) {
            worker.execute(() -> draw(page));
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req != PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        open(uri);
    }

    private void open(Uri uri) {
        worker.execute(() -> {
            try {
                ParcelFileDescriptor f = getContentResolver().openFileDescriptor(uri, "r");
                PdfRenderer r = new PdfRenderer(f);
                if (renderer != null) renderer.close();
                if (file != null) file.close();
                renderer = r;
                file = f;
                current = uri.toString();
                prefs.edit().putString("last", current).apply();
                js("onOpen(" + JSONObject.quote(name(uri)) + "," + r.getPageCount() + ","
                        + prefs.getInt("p_" + current, 0) + ")");
            } catch (Exception e) {
                js("onError('ফাইলটি খোলা যায়নি। ফোনে সেভ করা পিডিএফ বেছে নিন।')");
            }
        });
    }

    private void draw(int n) {
        if (renderer == null || n < 0 || n >= renderer.getPageCount()) return;
        try (PdfRenderer.Page p = renderer.openPage(n)) {
            int w = Math.min(getResources().getDisplayMetrics().widthPixels * 2, 1800);
            int h = Math.max(1, w * p.getHeight() / p.getWidth());
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
            bmp.recycle();
            prefs.edit().putInt("p_" + current, n).apply();
            js("onPage(" + n + ",'data:image/jpeg;base64,"
                    + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP) + "')");
        } catch (Exception | OutOfMemoryError e) {
            js("onError('এই পাতাটি দেখানো যায়নি।')");
        }
    }

    private String name(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (i >= 0 && c.getString(i) != null) return c.getString(i);
            }
        } catch (Exception ignored) { }
        return "বই";
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
