package app.folio.sketch;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.os.SystemClock;
import java.util.concurrent.atomic.AtomicInteger;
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
                Input input = new Input(token,rect,scale);
                helper = TouchHelper.create(web,TouchHelper.FEATURE_SF_TOUCH_RENDER,input);
                helper.setLimitRect(rect,new ArrayList<Rect>());
                helper.openRawDrawing();
                helper.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
                helper.setStrokeWidth((float)Math.max(1,Math.min(128,width*scale)));
                helper.setStrokeColor(Color.BLACK);
                helper.setRawDrawingEnabled(true);
                if (!helper.isRawDrawingCreated() || !helper.isRawDrawingRenderEnabled()
                        || !helper.isRawDrawingInputEnabled()) { fail(); return; }
                final float px = (float)Math.max(1,Math.min(128,width*scale));
                web.setOnTouchListener((v,event) -> input.motion(event,px));
                web.evaluateJavascript("booxReady("+session+")",null);
            } catch (RuntimeException | LinkageError ex) { fail(); }
        });
    }
    void close() {
        generation++;
        web.setOnTouchListener(null);
        for (Preview preview:previews) web.getOverlay().remove(preview);
        previews.clear();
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

    // A native overlay is used only when Android delivers stylus events.
    // Onyx may deliver the same stroke independently, or consume it entirely.
    private final ArrayList<Preview> previews=new ArrayList<>();
    private final class Preview extends Drawable {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path=new Path();
        final JSONArray samples=new JSONArray();
        final int pointer;
        final long down=SystemClock.uptimeMillis();
        boolean visible;
        Preview(int pointer,float width) {
            this.pointer=pointer;
            paint.setColor(Color.BLACK);
            paint.setStrokeWidth(width);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            setBounds(0,0,web.getWidth(),web.getHeight());
        }
        void show() {
            if(!visible){
                previews.add(this);
                web.getOverlay().add(this);
                visible=true;
            }
            invalidateSelf();
        }
        void finish(){
            if(previews.remove(this))web.getOverlay().remove(this);
            visible=false;
        }
        @Override public void draw(Canvas canvas){canvas.drawPath(path,paint);}
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);}
        @Override public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
    }

    private final class Input extends RawInputCallback {
        final int token;
        final Rect rect;
        final double scale;
        JSONArray points;
        Preview preview;
        final AtomicInteger begins=new AtomicInteger();
        volatile long rawDown=-10000;
        volatile boolean rawActive;
        void add(Preview line,float x,float y,float pressure) {
            if(!rect.contains((int)x,(int)y))return;
            if(line.samples.length()==0)line.path.moveTo(x,y);
            line.path.lineTo(x,y);
            try {
                line.samples.put(new JSONArray().put((x-rect.left)/scale)
                    .put((y-rect.top)/scale).put(Math.min(1f,pressure)));
            } catch(org.json.JSONException ignored) {}
        }
        boolean motion(MotionEvent e,float width) {
            if(token!=generation)return false;
            int action=e.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                if(preview!=null)preview.finish();
                preview=null;
                if(e.getToolType(0)!=MotionEvent.TOOL_TYPE_STYLUS ||
                   !rect.contains((int)e.getX(),(int)e.getY()))return false;
                preview=new Preview(e.getPointerId(0),width);
                web.requestUnbufferedDispatch(e);
            }
            Preview line=preview;
            if(line==null)return false;
            int i=e.findPointerIndex(line.pointer);
            if(action==MotionEvent.ACTION_CANCEL || i<0){
                line.finish();preview=null;return true;
            }
            for(int j=0;j<e.getHistorySize();j++)
                add(line,e.getHistoricalX(i,j),e.getHistoricalY(i,j),e.getHistoricalPressure(i,j));
            add(line,e.getX(i),e.getY(i),e.getPressure(i));
            // When the raw reader owns this stroke, leave the display to Onyx.
            if((rawActive && Math.abs(rawDown-line.down)<120) || (action==MotionEvent.ACTION_UP && !line.visible))line.finish();
            else line.show();
            if(action==MotionEvent.ACTION_UP ||
               (action==MotionEvent.ACTION_POINTER_UP && e.getActionIndex()==i)){
                preview=null;
                // Give the raw callback first opportunity to commit the final path.
                web.postDelayed(()->{
                    if(token!=generation || line.samples.length()==0){line.finish();return;}
                    web.evaluateJavascript("onBooxStroke("+session+","+line.samples+
                            ",'android',"+begins.get()+")",result->{
                        if(token!=generation)return;
                        web.postVisualStateCallback(token,new WebView.VisualStateCallback(){
                            @Override public void onComplete(long ignored){line.finish();}
                        });
                    });
                    web.postDelayed(line::finish,1200);
                },32);
            }
            return true;
        }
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
            if(token!=generation)return;
            begins.incrementAndGet();
            rawDown=SystemClock.uptimeMillis();
            rawActive=true;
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
            rawActive=false;
            if (points==null) return;
            append(p);
            if(points.length()>0) {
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
