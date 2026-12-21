package app.folio.sketch;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.*;
import android.view.MotionEvent;
import android.widget.Toast;
import java.io.OutputStream;
import static android.Manifest.permission.CAMERA;

public class Main extends Activity implements Runnable {
    WebView browser;
    PenAdapter pen;
    ValueCallback<Uri[]> callback;
    PermissionRequest camera;
    byte[] pending;
    String filename;
    private volatile boolean fastPen;
    @JavascriptInterface public void setFastPen(boolean enable) {
        fastPen = enable;
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (fastPen && event.getActionMasked() == MotionEvent.ACTION_DOWN
                && event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS && browser != null) {
            browser.requestUnbufferedDispatch(event);
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        browser = new WebView(this);
        WebSettings settings = browser.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setBlockNetworkLoads(true);
        browser.setWebChromeClient(new Chrome(this));
        browser.addJavascriptInterface(this, "FolioFiles");
        pen = new PenAdapter(browser);
        setContentView(browser);
        browser.loadUrl("file:///android_asset/Folio.html");
    }
    @Override public void onPause() {
        if (pen != null) pen.close();
        browser.onPause();
        super.onPause();
    }
    @Override public void onDestroy() {
        if (pen != null) pen.close();
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (pen != null && pen.inUse()) {
            pen.close();
            browser.evaluateJavascript("leaveBoox()",null);
        } else super.onBackPressed();
    }
    @Override public void onResume() {
        super.onResume();
        browser.onResume();
    }
    @JavascriptInterface public void exportFile(String name, String data) {
        pending = Base64.decode(data, Base64.DEFAULT);
        filename = name;
        runOnUiThread(this);
    }
    @Override public void run() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_TITLE, filename);
        startActivityForResult(intent, 2);
    }
    @Override public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request,result,data);
        if (request == 1 && callback != null) {
            callback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result,data));
            callback = null;
        } else if (request == 2) {
            byte[] buffer = pending;
            pending = null;
            if (result != RESULT_OK || data == null || buffer == null) return;
            try (OutputStream stream = getContentResolver().openOutputStream(data.getData())) {
                stream.write(buffer);
            } catch (Exception e) {
                Toast.makeText(this,"Could not save file",Toast.LENGTH_LONG).show();
            }
        }
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        if (camera == null) return;
        PermissionRequest p = camera;
        camera = null;
        if (checkSelfPermission(CAMERA) == 0) p.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        else p.deny();
    }
}
class Chrome extends WebChromeClient {
    Main owner;
    Chrome(Main activity) { owner = activity; }
    @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> cb, FileChooserParams options) {
        owner.callback = cb;
        owner.startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),1);
        return true;
    }
    @Override public void onPermissionRequest(PermissionRequest request) {
        if (owner.checkSelfPermission(CAMERA) == 0) {
            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
        } else {
            owner.camera = request;
            owner.requestPermissions(new String[]{CAMERA},3);
        }
    }
}
