package app.folio.sketch;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.RawInputCallback;
import com.onyx.android.sdk.pen.TouchHelper;
import com.onyx.android.sdk.pen.data.TouchPointList;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;

public final class Main extends Activity implements SurfaceHolder.Callback {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private SurfaceView paper;
    private TextView status, instructions, report;
    private Button start, review, control, clear;
    private TouchHelper pen;
    private boolean ready, running, live;
    private long started;
    private String flags;
    private Counts counts;
    private final Runnable timer=()->stop("Time up");
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String value,int size,boolean bold){
        TextView t=new TextView(this);
        t.setText(value); t.setTextSize(size); t.setTextColor(Color.BLACK);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0,dp(3),0,dp(3));
        return t;
    }
    private Button button(LinearLayout row,String title,boolean dark,Runnable action){
        Button b=new Button(this);
        b.setAllCaps(false); b.setText(title); b.setTextSize(15);
        b.setTextColor(dark?Color.WHITE:Color.BLACK);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(dark?Color.BLACK:Color.WHITE);bg.setCornerRadius(dp(7));bg.setStroke(dp(1),Color.BLACK);
        b.setBackground(bg);b.setPadding(dp(2),0,dp(2),0);
        b.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(50),1);
        lp.setMargins(dp(3),dp(4),dp(3),dp(4));row.addView(b,lp);
        return b;
    }
    private void enable(Button b,boolean on){b.setEnabled(on);b.setAlpha(on?1f:.36f);}
    private void controls(){
        enable(start,ready&&!running);enable(control,ready&&!running);
        enable(review,running);enable(clear,ready&&!running);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(14),dp(9),dp(14),dp(9));
        root.addView(label("BOOX Ink Test",24,true));
        root.addView(label(Build.MODEL+"   /   Android "+Build.VERSION.RELEASE+"   /   Pen SDK 1.5.4",13,false));
        status=label("Ready",18,true);root.addView(status);
        instructions=label("Tap Start. Draw 10 lines in the box with your pen. Watch for ink before lifting. Tap Results with a finger or wait 20 seconds.",15,false);
        root.addView(instructions);
        LinearLayout row=new LinearLayout(this);root.addView(row);
        start=button(row,"Start",true,()->begin(true));
        review=button(row,"Results",true,()->stop("Stopped"));
        control=button(row,"Control",false,()->begin(false));
        clear=button(row,"Clear",false,this::reset);
        FrameLayout border=new FrameLayout(this);
        border.setBackgroundColor(Color.BLACK);border.setPadding(dp(1),dp(1),dp(1),dp(1));
        paper=new SurfaceView(this);
        paper.setClickable(true);
        paper.getHolder().addCallback(this);
        border.addView(paper,new FrameLayout.LayoutParams(-1,-1));
        root.addView(border,new LinearLayout.LayoutParams(-1,0,1));
        report=label("",14,false);report.setTypeface(Typeface.MONOSPACE);
        ScrollView results=new ScrollView(this);results.addView(report);
        root.addView(results,new LinearLayout.LayoutParams(-1,dp(146)));
        setContentView(root);
        reset();
    }
    private void blank(){
        if(!ready || !paper.getHolder().getSurface().isValid())return;
        SurfaceHolder holder=paper.getHolder();
        Canvas c=null;
        try{c=holder.lockCanvas();if(c!=null)c.drawColor(Color.WHITE);}
        finally{if(c!=null)holder.unlockCanvasAndPost(c);}
    }
    private void reset(){
        status.setText("Ready");
        instructions.setText("Tap Start. Draw 10 lines in the box with your pen. Watch for ink before lifting. Tap Results with a finger or wait 20 seconds.");
        report.setText("Only Onyx can display strokes. Android events are counted only.\n\nControl disables Onyx rendering for comparison. Ink is temporary. No strokes are saved.");
        controls();blank();
    }
    private void begin(boolean render){
        if(running || !ready || !paper.hasWindowFocus() || paper.getWidth()<2 || paper.getHeight()<2)return;
        blank();
        live=render; counts=new Counts(); flags="SDK pending"; running=true;
        status.setText(render?"Onyx ink   /   20 seconds":"Control   /   20 seconds");
        instructions.setText("Draw 10 lines in the center. Tap Results with a finger. Ink may disappear when the test ends.");
        report.setText(render?"Watch the pen tip for instant ink. Counts appear after the test.":"Onyx rendering is off. The box should stay blank.");
        controls();
        paper.setKeepScreenOn(true);
        started=SystemClock.uptimeMillis();
        ui.postDelayed(timer,20000);
        // Allow the controls and white surface to reach the display before the SDK takes over.
        final Counts run=counts;
        paper.postOnAnimation(()->paper.postOnAnimation(()->{
            if(!running || counts!=run)return;
            if(!paper.hasWindowFocus() || !ready){stop("Surface unavailable");return;}
            try{
                Rect area=new Rect(0,0,paper.getWidth(),paper.getHeight());
                pen=TouchHelper.create(paper,TouchHelper.FEATURE_SF_TOUCH_RENDER,new Reader(run));
                pen.setLimitRect(area,new ArrayList<Rect>());
                pen.setStrokeWidth(dp(3));
                pen.openRawDrawing();
                pen.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
                pen.setStrokeColor(Color.BLACK);
                pen.setStrokeWidth(dp(3));
                pen.setRawDrawingEnabled(true);
                if(!render)pen.setRawDrawingRenderEnabled(false);
                flags="Created "+bit(pen.isRawDrawingCreated())+"  Input "+bit(pen.isRawDrawingInputEnabled())+
                    "  Render "+bit(pen.isRawDrawingRenderEnabled());
                if(!pen.isRawDrawingCreated() || !pen.isRawDrawingInputEnabled() ||
                        pen.isRawDrawingRenderEnabled()!=render)stop("SDK state mismatch");
            }catch(RuntimeException | LinkageError e){
                flags=e.getClass().getSimpleName()+" "+String.valueOf(e.getMessage());
                stop("SDK error");
            }
        }));
    }
    private static int bit(boolean b){return b?1:0;}
    private void stop(String reason){
        if(!running)return;
        running=false;
        ui.removeCallbacks(timer);
        paper.setKeepScreenOn(false);
        TouchHelper old=pen;pen=null;
        if(old!=null){
            try{old.setRawDrawingEnabled(false);}catch(RuntimeException|LinkageError e){flags+=" / stop error";}
            try{old.closeRawDrawing();}catch(RuntimeException|LinkageError e){flags+=" / close error";}
        }
        Counts r=counts;
        status.setText((live?"Onyx ink":"Control")+"   /   "+reason);
        instructions.setText(r.ends.get()>0?"Onyx reported completed strokes. Compare visible ink with Control.":"No completed Onyx strokes. Note whether ink appeared, then screenshot these counts.");
        report.setText("Onyx     starts "+r.starts+"   ends "+r.ends+"\n"+
            "         moves "+r.moves+"   lists "+r.lists+"   erase "+r.erasers+"\n"+
            "Android  down "+r.down+"   up "+r.up+"   cancel "+r.cancel+"\n"+
            "         moves "+r.motion+"   fingers "+r.fingers+"\n"+
            flags+"\n"+paper.getWidth()+" x "+paper.getHeight()+" px   /   "+(SystemClock.uptimeMillis()-started)+" ms");
        controls();paper.invalidate();
    }
    // Count touches before dispatch. No event is converted to a path, paint or bitmap.
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(running){
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_CANCEL)counts.cancel.incrementAndGet();
            int[] pos=new int[2];paper.getLocationInWindow(pos);
            for(int i=0;i<e.getPointerCount();i++){
                if(a!=MotionEvent.ACTION_MOVE && i!=e.getActionIndex())continue;
                float x=e.getX(i)-pos[0],y=e.getY(i)-pos[1];
                if(x<0||y<0||x>=paper.getWidth()||y>=paper.getHeight())continue;
                boolean down=a==MotionEvent.ACTION_DOWN||a==MotionEvent.ACTION_POINTER_DOWN;
                if(e.getToolType(i)==MotionEvent.TOOL_TYPE_STYLUS){
                    if(down)counts.down.incrementAndGet();
                    if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_POINTER_UP)counts.up.incrementAndGet();
                    if(a==MotionEvent.ACTION_MOVE)counts.motion.incrementAndGet();
                }else if(down && e.getToolType(i)==MotionEvent.TOOL_TYPE_FINGER)counts.fingers.incrementAndGet();
            }
        }
        return super.dispatchTouchEvent(e);
    }
    private static final class Counts {
        final AtomicInteger starts=new AtomicInteger(),ends=new AtomicInteger(),moves=new AtomicInteger(),
            lists=new AtomicInteger(),erasers=new AtomicInteger(),down=new AtomicInteger(),
            up=new AtomicInteger(),cancel=new AtomicInteger(),motion=new AtomicInteger(),fingers=new AtomicInteger();
    }
    private static final class Reader extends RawInputCallback {
        final Counts r;
        Reader(Counts r){this.r=r;}
        @Override public void onBeginRawDrawing(boolean b,TouchPoint p){r.starts.incrementAndGet();}
        @Override public void onEndRawDrawing(boolean b,TouchPoint p){r.ends.incrementAndGet();}
        @Override public void onRawDrawingTouchPointMoveReceived(TouchPoint p){r.moves.incrementAndGet();}
        @Override public void onRawDrawingTouchPointListReceived(TouchPointList l){r.lists.incrementAndGet();}
        @Override public void onBeginRawErasing(boolean b,TouchPoint p){r.erasers.incrementAndGet();}
        @Override public void onEndRawErasing(boolean b,TouchPoint p){}
        @Override public void onRawErasingTouchPointMoveReceived(TouchPoint p){}
        @Override public void onRawErasingTouchPointListReceived(TouchPointList l){}
    }
    @Override public void surfaceCreated(SurfaceHolder h){ready=true;controls();blank();}
    @Override public void surfaceChanged(SurfaceHolder h,int format,int w,int height){stop("Surface changed");blank();}
    @Override public void surfaceDestroyed(SurfaceHolder h){ready=false;stop("Surface closed");controls();}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(!focused)stop("Focus lost");}
    @Override protected void onPause(){stop("Paused");super.onPause();}
    @Override public void onBackPressed(){if(running)stop("Stopped");else super.onBackPressed();}
}
