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
    private Button start, auto, rearm, review, control, clear;
    private TouchHelper pen;
    private boolean ready, running, sampling;
    private int trial;
    private String title, stage;
    private Object renderer;
    private ScrollView results;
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
        enable(auto,ready&&!running);enable(rearm,ready&&!running);enable(review,sampling);enable(clear,ready&&!running);
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        root.setPadding(dp(14),dp(9),dp(14),dp(9));
        root.addView(label("BOOX Ink Test 2",24,true));
        root.addView(label(Build.MODEL+"   /   Android "+Build.VERSION.RELEASE+"   /   Pen SDK 1.5.4",13,false));
        status=label("Ready",16,true);status.setLines(1);root.addView(status);
        instructions=label("Choose a mode. Wait for DRAW, then make 10 pen strokes. Watch for ink before lifting.",15,false);
        instructions.setLines(2);root.addView(instructions);
        LinearLayout row=new LinearLayout(this);root.addView(row);
        auto=button(row,"Auto",true,()->begin("Auto"));
        start=button(row,"SF",true,()->begin("SF"));
        rearm=button(row,"Rearm",true,()->begin("Rearm"));
        control=button(row,"Control",false,()->begin("Control"));
        row=new LinearLayout(this);root.addView(row);
        review=button(row,"Results",true,()->stop("Stopped"));

        clear=button(row,"Clear",false,this::reset);
        FrameLayout border=new FrameLayout(this);
        border.setBackgroundColor(Color.BLACK);border.setPadding(dp(1),dp(1),dp(1),dp(1));
        paper=new SurfaceView(this);
        paper.setClickable(true);
        paper.getHolder().addCallback(this);
        border.addView(paper,new FrameLayout.LayoutParams(-1,-1));
        root.addView(border,new LinearLayout.LayoutParams(-1,0,1));
        report=label("",14,false);report.setTypeface(Typeface.MONOSPACE);
        results=new ScrollView(this);results.addView(report);
        root.addView(results,new LinearLayout.LayoutParams(-1,dp(222)));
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
        instructions.setText("Choose a mode. Wait for DRAW, then make 10 pen strokes. Watch for ink before lifting.");
        report.setText("Auto checks the SDK choice. SF requests the hardware renderer. Rearm enables it again after opening.\nAndroid counts touches only.\n\nControl disables Onyx rendering for comparison. Ink is temporary. No strokes are saved.");
        controls();blank();
    }
    // Inspect the bundled pen SDK only. Never create a second native reader.
    private Object field(Object owner,String type) throws ReflectiveOperationException {
        for(java.lang.reflect.Field f:owner.getClass().getDeclaredFields()){
            if(java.lang.reflect.Modifier.isStatic(f.getModifiers()) ||
                !f.getType().getSimpleName().equals(type))continue;
            f.setAccessible(true);
            return f.get(owner);
        }
        throw new NoSuchFieldException(type);
    }
    private String error(Throwable t){
        if(t.getCause()!=null)t=t.getCause();
        return t.getClass().getSimpleName()+" "+String.valueOf(t.getMessage());
    }
    private String readerState(){
        if(renderer==null)return "unknown";
        try{
            Object manager=field(renderer,"RawInputManager");
            if(manager==null)return "no manager";
            Object reader=field(manager,"RawInputReader");
            if(reader==null)return "absent";
            return Boolean.TRUE.equals(reader.getClass().getMethod("isFdValid").invoke(reader))?"valid":"invalid";
        }catch(ReflectiveOperationException|RuntimeException|LinkageError e){return "? "+error(e);}
    }
    private void sample(String when){
        flags+="\n"+when+" ";
        try{
            boolean created=pen.isRawDrawingCreated();
            flags+=bit(created)+"/"+bit(pen.isRawDrawingInputEnabled())+"/"+bit(pen.isRawDrawingRenderEnabled())
                +"  reader "+(created?readerState():"unchecked");
        }catch(RuntimeException|LinkageError e){flags+=error(e);}
    }
    private void begin(String mode){
        if(running || !ready || !paper.hasWindowFocus() || paper.getWidth()<2 || paper.getHeight()<2)return;
        boolean render=!mode.equals("Control"), retry=mode.equals("Rearm");
        title="#"+(++trial)+" "+mode+" / requested render "+bit(render);
        final Counts run=counts=new Counts();
        flags=title; running=true; sampling=false; renderer=null;
        started=SystemClock.uptimeMillis();
        status.setText(title);
        instructions.setText("Preparing. Wait for DRAW.");
        report.setText("");results.scrollTo(0,0);blank();controls();
        paper.setKeepScreenOn(true);
        paper.postDelayed(()->{
            if(!running || counts!=run)return;
            if(!paper.hasWindowFocus() || !ready){stop("Surface unavailable");return;}
            try{
                stage="create";
                Rect area=new Rect(0,0,paper.getWidth(),paper.getHeight());
                pen=mode.equals("Auto")?TouchHelper.create(paper,new Reader(run)):
                    TouchHelper.create(paper,TouchHelper.FEATURE_SF_TOUCH_RENDER,new Reader(run));
                try{
                    renderer=((java.util.List<?>)field(pen,"List")).get(0);
                    flags+=" / "+renderer.getClass().getSimpleName();
                }catch(ReflectiveOperationException|RuntimeException|LinkageError e){flags+=" / renderer ? "+error(e);}
                if(mode.equals("Auto") && (renderer==null || !renderer.getClass().getSimpleName().equals("SFTouchRender"))){
                    pen=null;stop("Auto skipped");return;
                }
                stage="bounds";
                if(!retry)pen.setLimitRect(area,new ArrayList<Rect>());
                stage="open";
                pen.openRawDrawing();
                stage="configure";
                if(retry)pen.setLimitRect(area,new ArrayList<Rect>());
                pen.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
                pen.setStrokeColor(Color.BLACK);
                pen.setStrokeWidth(dp(3));
                stage="enable";
                pen.setRawDrawingEnabled(true);
                if(!render)pen.setRawDrawingRenderEnabled(false);
                flags+="\nCreated/Input/Render";
                sample("Open ");
                paper.postDelayed(()->{
                    if(!running || counts!=run)return;
                    try{
                        if(retry)pen.forceSetRawDrawingEnabled(true);
                        sample("Ready");
                        sampling=true;started=SystemClock.uptimeMillis();
                        instructions.setText("DRAW 10 lines now. Tap Results or wait 20 s.");
                        controls();ui.postDelayed(timer,20000);
                    }catch(RuntimeException|LinkageError e){flags+="\nRearm "+error(e);stop("SDK error");}
                },600);
            }catch(RuntimeException|LinkageError e){
                flags+="\n"+stage+" "+error(e);
                stop("SDK error");
            }
        },350);
    }
    private static int bit(boolean b){return b?1:0;}
    private void stop(String reason){
        if(!running)return;
        running=false; sampling=false;
        if(pen!=null)sample("End  ");
        ui.removeCallbacks(timer);
        paper.setKeepScreenOn(false);
        TouchHelper old=pen;pen=null;
        if(old!=null){
            try{old.setRawDrawingEnabled(false);}catch(RuntimeException|LinkageError e){flags+=" / stop error";}
            try{old.closeRawDrawing();}catch(RuntimeException|LinkageError e){flags+=" / close error";}
        }
        Counts r=counts;
        status.setText(title+"   /   "+reason);
        instructions.setText(reason.equals("Auto skipped")?"SF renderer unconfirmed. Try SF next.":r.ends.get()>0?"Onyx reported completed strokes. Compare visible ink with Control.":"No completed Onyx strokes. Note whether ink appeared, then screenshot these counts.");
        results.scrollTo(0,0);
        report.setText("Onyx     starts "+r.starts+"   ends "+r.ends+"\n"+
            "         moves "+r.moves+"   lists "+r.lists+"   erase "+r.erasers+"\n"+
            "Android  down "+r.down+"   up "+r.up+"   cancel "+r.cancel+"\n"+
            "         moves "+r.motion+"   fingers "+r.fingers+"\n"+
            flags+"\n"+paper.getWidth()+" x "+paper.getHeight()+" px   /   "+(SystemClock.uptimeMillis()-started)+" ms");
        renderer=null;controls();paper.invalidate();
    }
    // Count touches before dispatch. No event is converted to a path, paint or bitmap.
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(sampling){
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
