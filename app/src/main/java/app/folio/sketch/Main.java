package app.folio.sketch;

import android.app.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.onyx.android.sdk.api.device.epd.EpdController;
import com.onyx.android.sdk.api.device.epd.UpdateMode;
import com.onyx.android.sdk.data.note.TouchPoint;
import com.onyx.android.sdk.pen.RawInputCallback;
import com.onyx.android.sdk.pen.TouchHelper;
import com.onyx.android.sdk.pen.data.TouchPointList;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

public class Main extends Activity {
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    Paper paper;
    Session session;
    final int[] colors={Color.BLACK,0xffb42020,0xff1548a0};
    final int[] widths={6,16,32};
    int brush;
    boolean menu,defaultRegion;
    String contextState="OK";
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        try{com.onyx.android.sdk.rx.RxManager.Builder.initAppContext(getApplicationContext());}
        catch(RuntimeException|LinkageError e){contextState=e.getClass().getSimpleName();}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        paper=new Paper();
        setContentView(paper);
        paper.post(()->options(null));
    }
    void options(Session previous){
        if(menu||isFinishing()||isDestroyed())return;
        menu=true;
        stop();
        LinearLayout controls=new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(36,16,36,16);
        TextView info=new TextView(this);
        info.setTextSize(16);info.setTextColor(Color.BLACK);
        info.setText((previous==null?"":previous.report()+"\n\n")+
            "Select a brush to start a fresh page. Wait for READY. Draw 10 lines and watch for ink before lifting. Tap once with a finger for results.\n\nOnly Onyx can preview ink. Pages are temporary.");
        controls.addView(info);
        CheckBox region=new CheckBox(this);
        region.setText("Use SDK default area (skip setLimitRect)");
        region.setChecked(defaultRegion);
        controls.addView(region);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(controls);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(previous==null?"Native Ink Lab":"Ink results")
            .setView(scroll).setNegativeButton("Exit",(d,i)->finish()).setCancelable(false).create();
        String[] labels={"Black   /   6 px","Red   /   16 px","Blue   /   32 px"};
        for(int i=0;i<labels.length;i++){
            int index=i;
            Button button=new Button(this);button.setText(labels[i]);
            button.setOnClickListener(v->{
                defaultRegion=region.isChecked();brush=index;dialog.dismiss();menu=false;
                paper.post(()->start());
            });
            controls.addView(button);
        }
        dialog.show();
    }
    void start(){
        if(menu||session!=null||isFinishing()||isDestroyed()||!paper.hasWindowFocus()||paper.getWidth()<1)return;
        paper.bitmap=Bitmap.createBitmap(paper.getWidth(),paper.getHeight(),Bitmap.Config.ARGB_8888);
        paper.bitmap.eraseColor(Color.WHITE);
        Session s=new Session();session=s;paper.invalidate();
        try{
            s.sdk=TouchHelper.create(paper,TouchHelper.FEATURE_ALL_TOUCH_RENDER,s,false);
            worker.execute(s::open);
        }catch(RuntimeException|LinkageError e){s.fail(e);}
    }
    void stop(){
        Session old=session;session=null;
        if(old==null)return;
        old.ready=false;
        worker.execute(()->{
            if(old.sdk==null)return;
            try{old.sdk.setRawDrawingEnabled(false);}catch(RuntimeException|LinkageError ignored){}
            try{old.sdk.closeRawDrawing();}catch(RuntimeException|LinkageError ignored){}
        });
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(paper==null||menu)return;
        if(focused)paper.post(()->start());else stop();
    }
    @Override public void onPause(){stop();super.onPause();}
    @Override public void onDestroy(){stop();worker.shutdown();super.onDestroy();}
    @Override public void onBackPressed(){if(session!=null)options(session);else super.onBackPressed();}

    final class Paper extends View {
        Bitmap bitmap;
        final Paint text=new Paint(Paint.ANTI_ALIAS_FLAG);
        Paper(){super(Main.this);text.setTextSize(16*getResources().getDisplayMetrics().scaledDensity);}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){
            super.onSizeChanged(w,h,ow,oh);
            if(session!=null){stop();post(()->start());}
        }
        @Override protected void onDraw(Canvas c){
            c.drawColor(Color.WHITE);
            Session s=session;
            if(s==null)return;
            c.drawBitmap(bitmap,0,0,null);
            text.setColor(s.color);
            c.drawText(s.ready?"READY    /    Finger tap for results":"Preparing pen...",24,text.getTextSize()*2,text);
        }
        @Override public boolean onTouchEvent(MotionEvent event){
            Session s=session;
            if(s==null)return true;
            int action=event.getActionMasked(),type=event.getToolType(0);
            if(type==MotionEvent.TOOL_TYPE_FINGER){
                if(action==MotionEvent.ACTION_UP&&event.getEventTime()-event.getDownTime()<450)
                    post(()->{if(session==s)options(s);});
                return true;
            }
            if(!s.ready)return true;
            if(action==MotionEvent.ACTION_DOWN)s.down++;
            if(action==MotionEvent.ACTION_UP)s.up++;
            if(action==MotionEvent.ACTION_MOVE)s.motion++;
            s.androidPeak=Math.max(s.androidPeak,event.getPressure());
            try{s.sdk.onTouchEvent(event);}catch(RuntimeException|LinkageError e){s.fail(e);}
            return true;
        }
    }
    static final class Sample {
        final float x,y,p;
        Sample(TouchPoint point){x=(float)point.getX();y=(float)point.getY();p=(float)point.getPressure();}
    }
    final class Session extends RawInputCallback {
        final int color=colors[brush],width=widths[brush];
        final Rect area=new Rect(0,0,paper.getWidth(),paper.getHeight());
        TouchHelper sdk;
        volatile boolean ready;
        volatile String status="Opening";
        int active,starts,ends,moves,lists,points,eraseStarts,eraseEnds,eraseMoves,eraseLists,refresh,painted;
        int down,up,motion;
        float androidPeak,peak;
        final boolean skip=defaultRegion;
        volatile String mapping="pending";
        int positive,zero,inside;
        float minX=Float.POSITIVE_INFINITY,minY=minX,maxX=Float.NEGATIVE_INFINITY,maxY=maxX;
        Sample last;
        String mappingReport(){
            try{
                RectF raw=EpdController.mapToRawTouchPoint(paper,new RectF(area));
                if(raw==null)return "null raw area";
                String size=Math.round(raw.width())+" x "+Math.round(raw.height());
                Matrix transform=EpdController.getRawTouchPointToScreenMatrix();
                if(transform==null)return size+" / no matrix";
                RectF back=new RectF();
                transform.mapRect(back,raw);
                return size+" / back "+Math.round(back.width())+" x "+Math.round(back.height());
            }catch(RuntimeException|LinkageError e){return e.getClass().getSimpleName();}
        }
        final ArrayList<Sample> stream=new ArrayList<>(),batch=new ArrayList<>();
        void open(){
            try{
                sdk.setStrokeWidth(width);
                sdk.enableFingerTouch(false);
                sdk.onlyEnableFingerTouch(false);
                sdk.setStrokeColor(color);
                if(!skip)sdk.setLimitRect(area,new ArrayList<Rect>());
                sdk.openRawDrawing();
                sdk.setStrokeStyle(TouchHelper.STROKE_STYLE_PENCIL);
                sdk.setStrokeWidth(width);
                sdk.setStrokeColor(color);
                sdk.setRawDrawingRenderEnabled(false);
                sdk.setRawDrawingEnabled(true);
                mapping=mappingReport();
                status="Created / input / render   "+sdk.isRawDrawingCreated()+" / "+sdk.isRawDrawingInputEnabled()+" / "+sdk.isRawDrawingRenderEnabled();
                paper.post(()->{if(session==this){ready=true;paper.invalidate();}});
            }catch(RuntimeException|LinkageError e){fail(e);}
        }
        void fail(Throwable e){
            status=e.getClass().getSimpleName()+" "+e.getMessage();
            paper.post(()->{if(session==this)options(this);});
        }
        void add(ArrayList<Sample> dest,TouchPoint p){
            if(p==null)return;
            Sample q=new Sample(p);
            if(!Float.isFinite(q.x)||!Float.isFinite(q.y))return;
            dest.add(q);peak=Math.max(peak,q.p);
        }
        void begin(TouchPoint p){stream.clear();batch.clear();add(stream,p);}
        void receive(TouchPointList l){
            if(l==null||l.getPoints()==null)return;
            for(TouchPoint p:l.getPoints()){add(batch,p);points++;}
        }
        void finishLine(TouchPoint p,boolean erase){
            add(stream,p);
            ArrayList<Sample> path=new ArrayList<>(batch.size()>=2&&batch.size()>=stream.size()-2?batch:stream);
            stream.clear();batch.clear();
            if(path.isEmpty())return;
            paper.post(()->{
                if(session!=this)return;
                Canvas c=new Canvas(paper.bitmap);
                Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
                pen.setColor(erase?Color.WHITE:color);pen.setStrokeCap(Paint.Cap.ROUND);
                pen.setStrokeWidth(erase?width*3:width);
                Sample prev=path.get(0);c.drawPoint(prev.x,prev.y,pen);
                for(Sample q:path){c.drawLine(prev.x,prev.y,q.x,q.y,pen);prev=q;}
                painted++;paper.invalidate();
            });
        }
        @Override public synchronized void onPenActive(TouchPoint p){active++;if(p!=null){last=new Sample(p);peak=Math.max(peak,last.p);
                if(last.p>0){
                    positive++;
                    if(last.x==0&&last.y==0)zero++;
                    if(last.x>0&&last.y>0&&last.x<area.width()&&last.y<area.height())inside++;
                    minX=Math.min(minX,last.x);maxX=Math.max(maxX,last.x);
                    minY=Math.min(minY,last.y);maxY=Math.max(maxY,last.y);
                }}}
        @Override public synchronized void onBeginRawDrawing(boolean b,TouchPoint p){starts++;begin(p);}
        @Override public synchronized void onRawDrawingTouchPointMoveReceived(TouchPoint p){moves++;add(stream,p);}
        @Override public synchronized void onRawDrawingTouchPointListReceived(TouchPointList l){lists++;receive(l);}
        @Override public synchronized void onEndRawDrawing(boolean b,TouchPoint p){ends++;finishLine(p,false);}
        @Override public synchronized void onBeginRawErasing(boolean b,TouchPoint p){eraseStarts++;begin(p);}
        @Override public synchronized void onRawErasingTouchPointMoveReceived(TouchPoint p){eraseMoves++;add(stream,p);}
        @Override public synchronized void onRawErasingTouchPointListReceived(TouchPointList l){eraseLists++;receive(l);}
        @Override public synchronized void onEndRawErasing(boolean b,TouchPoint p){eraseEnds++;finishLine(p,true);}
        @Override public synchronized void onPenUpRefresh(RectF region){
            refresh++;
            paper.post(()->{if(session==this)try{EpdController.invalidate(paper,UpdateMode.GU);}
                catch(RuntimeException|LinkageError e){paper.invalidate();}});
        }
        synchronized String report(){
            return "Lab 2   /   context "+contextState+"   /   "+(skip?"SDK default":"Full rect")+
                "\nRaw area "+mapping+
                "\nPressure > 0: "+positive+"   at origin "+zero+"   inside "+inside+
                (positive==0?"":"\nPressed X "+Math.round(minX)+" to "+Math.round(maxX)+"   Y "+Math.round(minY)+" to "+Math.round(maxY))+
                "\n"+status+"\n"+area.width()+" x "+area.height()+" px   /   "+width+" px brush"+
                "\nOnyx active "+active+"   /   peak pressure "+peak+
                "\nLast active XY "+(last==null?"none":Math.round(last.x)+", "+Math.round(last.y))+
                "\nStarts "+starts+"   moves "+moves+"   ends "+ends+
                "\nLists "+lists+"   points "+points+"   refresh "+refresh+
                "\nEraser starts / moves / lists / ends  "+eraseStarts+" / "+eraseMoves+" / "+eraseLists+" / "+eraseEnds+
                "\nBitmap strokes "+painted+
                "\nAndroid down / moves / up  "+down+" / "+motion+" / "+up+
                "\nAndroid peak pressure "+String.format(Locale.US,"%.3f",androidPeak);
        }
    }
}
