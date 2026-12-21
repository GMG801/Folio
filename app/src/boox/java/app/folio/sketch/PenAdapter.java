package app.folio.sketch;

import android.graphics.Rect;
import android.os.Build;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import com.onyx.android.sdk.pen.*;
import com.onyx.android.sdk.pen.data.TouchPointList;
import com.onyx.android.sdk.data.note.*;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONArray;

// The Onyx renderer handles pen-down feedback. Send only completed strokes to
// Folio, then wait for the WebView to display the permanent ink before rearming.
public final class PenAdapter {
    private final WebView web;
    private TouchHelper helper;
    private int session;
    private volatile int generation;
    private final Runnable timeout = () -> fail();

    PenAdapter(WebView web) {
        this.web = web;
        String brand = (Build.MANUFACTURER + " " + Build.BRAND + " " + Build.MODEL).toLowerCase(Locale.ROOT);
        if (brand.contains("onyx") || brand.contains("boox"))
            web.addJavascriptInterface(this, "BooxInk");
    }

    boolean inUse() { return helper != null; }

    @JavascriptInterface public void stop() { web.post(this::close); }

    @JavascriptInterface public void start(int id, double x, double y, double w,
                                            double h, double viewport, double width) {
        web.post(() -> {
            close();
            session = id;
            if (!web.isShown() || !web.hasWindowFocus() || viewport <= 0) { fail(); return; }
            double scale = web.getWidth()/viewport;
            Rect rect = new Rect((int)Math.ceil(x*scale),(int)Math.ceil(y*scale),
                (int)Math.floor((x+w)*scale),(int)Math.floor((y+h)*scale));
            if (!rect.intersect(0,0,web.getWidth(),web.getHeight())) { fail(); return; }
            try {
                int token = generation;
                helper = TouchHelper.create(web,new Input(token,rect,scale));
                helper.setLimitRect(rect,new ArrayList<Rect>());
                helper.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
                helper.setStrokeWidth((float)Math.max(1,Math.min(128,width*scale)));
                helper.openRawDrawing();
                helper.setRawInputReaderEnable(true);
                helper.setRawDrawingRenderEnabled(true);
                helper.setRawDrawingEnabled(true);
                web.evaluateJavascript("booxReady("+session+")",null);
            } catch (RuntimeException | LinkageError ex) { fail(); }
        });
    }
    void close() {
        generation++;
        web.removeCallbacks(timeout);
        TouchHelper old=helper;
        helper=null;
        if (old!=null) {
            try { old.setRawDrawingEnabled(false); } catch (RuntimeException | LinkageError ignored) {}
            try { old.closeRawDrawing(); } catch (RuntimeException | LinkageError ignored) {}
        }
        web.invalidate();
    }
    void fail() {
        int id=session;
        close();
        web.evaluateJavascript("booxFailed("+id+")",null);
    }
    private void commit(int token, String samples) {
        if (token!=generation || helper==null) return;
        try {
            helper.setRawDrawingEnabled(false);
            web.removeCallbacks(timeout);
            web.postDelayed(timeout,2500);
            web.evaluateJavascript("onBooxStroke("+session+","+samples+")",result -> {
                if (token!=generation) return;
                if (!"true".equals(result)) { fail(); return; }
                web.invalidate();
                web.postVisualStateCallback(token,new WebView.VisualStateCallback(){
                    @Override public void onComplete(long ignored) {
                        if (token!=generation || helper==null) return;
                        web.removeCallbacks(timeout);
                        web.postOnAnimation(() -> {
                            if (token!=generation || helper==null) return;
                            try { helper.setRawDrawingEnabled(true); }
                            catch (RuntimeException | LinkageError ex) { fail(); }
                        });
                    }
                });
            });
        } catch (RuntimeException | LinkageError ex) { fail(); }
    }

    private final class Input extends RawInputCallback {
        final int token;
        final Rect rect;
        final double scale;
        JSONArray points;
        Input(int token,Rect rect,double scale) {
            this.token=token; this.rect=rect; this.scale=scale;
        }
        void append(TouchPoint p) {
            if (p==null || points==null || generation!=token) return;
            try {
                double x=p.getX(),y=p.getY();
                if (!rect.contains((int)x,(int)y)) return;
                double pressure=p.getPressure();
                if (pressure>1) pressure=Math.min(1,pressure/4096.0);
                points.put(new JSONArray().put((x-rect.left)/scale)
                    .put((y-rect.top)/scale).put(pressure));
            } catch (Exception ex) { web.post(() -> { if(token==generation) fail(); }); }
        }
        @Override public synchronized void onBeginRawDrawing(boolean b, TouchPoint p) {
            points=new JSONArray(); append(p);
        }
        @Override public synchronized void onRawDrawingTouchPointMoveReceived(TouchPoint p) { append(p); }
        @Override public synchronized void onRawDrawingTouchPointListReceived(TouchPointList list) {
            // Some firmware delivers the full batch with few or no move callbacks.
            if (generation!=token || list==null || list.getPoints()==null) return;
            JSONArray live=points;
            points=new JSONArray();
            for (TouchPoint sample:list.getPoints()) append(sample);
            if (live!=null && live.length()>points.length()) points=live;
        }
        @Override public synchronized void onEndRawDrawing(boolean b, TouchPoint p) {
            if (points==null) return;
            append(p);
            if(points.length()==0) {
                web.post(() -> { if(token==generation) fail(); });
            } else {
                String payload=points.toString();
                web.post(() -> commit(token,payload));
            }
            points=null;
        }
        @Override public void onBeginRawErasing(boolean b,TouchPoint p) {
            web.post(() -> {
                if(token!=generation)return;
                close();
                web.evaluateJavascript("leaveBoox();choose('Erase')",null);
            });
        }
        @Override public void onEndRawErasing(boolean b, TouchPoint p) {}
        @Override public void onRawErasingTouchPointMoveReceived(TouchPoint p) {}
        @Override public void onRawErasingTouchPointListReceived(TouchPointList list) {}
    }
}
