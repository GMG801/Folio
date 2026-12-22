package app.folio.sketch;

import android.app.*;
import com.onyx.android.sdk.device.Device;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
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
    volatile Session session;
    void loadCrash(TextView view){
        if(android.os.Build.VERSION.SDK_INT<31)return;
        new Thread(()->{
            try{
                for(ApplicationExitInfo e:getSystemService(ActivityManager.class)
                        .getHistoricalProcessExitReasons(getPackageName(),0,12)){
                    if(e.getReason()!=ApplicationExitInfo.REASON_CRASH_NATIVE)continue;
                    String report;
                    try(java.io.InputStream in=e.getTraceInputStream()){
                        report=in==null?"Trace unavailable":Trace.read(in);
                    }catch(Exception ex){report="Trace unavailable ("+ex.getClass().getSimpleName()+")";}
                    String msg="Latest native crash "+new java.util.Date(e.getTimestamp())+"\n"+report;
                    view.post(()->view.setText(msg));
                    break;
                }
            }catch(RuntimeException ignored){}
        },"ExitReport").start();
    }

    // Android debuggerd tombstone.proto. Only extract the abort and crashing thread.
    static final class Trace {
        final byte[] data;
        int pos,end;
        Trace(byte[] b,int start,int limit){data=b;pos=start;end=limit;}
        long number(){
            long v=0;
            for(int shift=0;shift<64&&pos<end;shift+=7){
                int x=data[pos++]&255;
                v|=(long)(x&127)<<shift;
                if(x<128)return v;
            }
            throw new IllegalArgumentException();
        }
        java.util.List<Trace> fields(int id,int wire,int limit){
            java.util.List<Trace> out=new java.util.ArrayList<>();
            Trace r=new Trace(data,pos,end);
            while(r.pos<end&&out.size()<limit){
                int tag=(int)r.number(),type=tag&7,start=r.pos;
                long size;
                switch(type){
                    case 0:r.number();size=0;break;
                    case 1:size=8;break;
                    case 2:size=r.number();start=r.pos;break;
                    case 5:size=4;break;
                    default:throw new IllegalArgumentException();
                }
                if(size<0||size>end-r.pos)throw new IllegalArgumentException();
                r.pos+=(int)size;
                if((tag>>>3)==id&&type==wire)out.add(new Trace(data,start,r.pos));
            }
            return out;
        }
        long value(int id){
            for(Trace t:fields(id,0,1))return t.number();
            return 0;
        }
        String str(int id,int max){
            for(Trace t:fields(id,2,1))return new String(data,t.pos,Math.min(max,t.end-t.pos),
                    java.nio.charset.StandardCharsets.UTF_8).replace('\n',' ');
            return "";
        }
        static String read(java.io.InputStream in)throws java.io.IOException{
            java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream();
            byte[] buf=new byte[16384];
            int n;
            while((n=in.read(buf))!=-1){
                if(out.size()+n>8388608)return "Trace exceeds 8 MiB";
                out.write(buf,0,n);
            }
            Trace root=new Trace(out.toByteArray(),0,out.size());
            long tid=root.value(6);
            StringBuilder s=new StringBuilder("Abort: ").append(root.str(14,480));
            for(Trace entry:root.fields(16,2,2048)){
                if(entry.value(1)!=tid)continue;
                for(Trace t:entry.fields(2,2,1)){
                    s.append("\nThread ").append(t.str(2,64));
                    for(Trace f:t.fields(4,2,16)){
                        String file=f.str(6,512);
                        s.append("\n").append(file.substring(file.lastIndexOf('/')+1))
                            .append(" +0x").append(Long.toHexString(f.value(1))).append(" ").append(f.str(4,90));
                    }
                }
                break;
            }
            return s.toString();
        }
    }

    String previousExit(){
        if(Build.VERSION.SDK_INT<30)return "";
        try{
            java.util.List<ApplicationExitInfo> exits=getSystemService(ActivityManager.class)
                .getHistoricalProcessExitReasons(getPackageName(),0,1);
            if(exits.isEmpty())return "No previous exit recorded.\n";
            ApplicationExitInfo e=exits.get(0);
            String reason;
            switch(e.getReason()){
                case ApplicationExitInfo.REASON_CRASH:reason="Java crash";break;
                case ApplicationExitInfo.REASON_CRASH_NATIVE:reason="Native crash";break;
                case ApplicationExitInfo.REASON_ANR:reason="App unresponsive";break;
                case ApplicationExitInfo.REASON_LOW_MEMORY:reason="Low memory";break;
                case ApplicationExitInfo.REASON_SIGNALED:reason="Signal";break;
                default:reason="Reason "+e.getReason();
            }
            return "Last exit: "+reason+" / status "+e.getStatus()+" / "+new java.util.Date(e.getTimestamp())+
                "\nLast sampled RSS "+e.getRss()/1024+" MB\n";
        }catch(RuntimeException ignored){return "Exit history unavailable\n";}
    }
    final int[] colors={Color.BLACK,0xffb42020,0xff1548a0};
    final int[] widths={6,16,32};
    int brush,mode;
    final String[] modes={"Fixed","Fountain","Dynamic"};
    int low=30,high=100,gamma=100,smooth=45;
    boolean guard=true;
    SeekBar slider(LinearLayout box,String name,int min,int max,int value){
        TextView label=new TextView(this);label.setTextColor(Color.BLACK);
        SeekBar bar=new SeekBar(this);bar.setMin(min);bar.setMax(max);bar.setProgress(value);
        label.setText(name+"  "+value+"%");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){label.setText(name+"  "+p+"%");}
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){}
        });
        box.addView(label);box.addView(bar);return bar;
    }
    static final class Curve {
        float filtered=-1;
        float next(float raw,int base,int min,int max,int exponent,int smoothing,boolean protect){
            float p=Float.isFinite(raw)?Math.min(1,Math.max(0,raw/4095f)):0;
            if(filtered<0)filtered=p;
            else if(!protect||p>0.025f)
                filtered+=(p-filtered)*(1-smoothing/100f);
            return Math.max(1,base*(min+(max-min)*(float)Math.pow(filtered,exponent/100.0))/100f);
        }
    }
    boolean menu,defaultRegion,redetect;
    static String issue(Throwable e){
        Throwable root=e.getCause()==null?e:e.getCause();
        String detail=root.getMessage();
        if(detail==null)return root.getClass().getSimpleName();
        return root.getClass().getSimpleName()+": "+detail.substring(0,Math.min(120,detail.length()));
    }
    String contextState="OK";
    private static String compatibility;
    // The SDM driver resolves static methods here. View is the host argument.
    private static final String DISPLAY_HELPER="android.onyx.ViewUpdateHelper";
    // SDMDevice caches its method lookups. Configure the lab process before
    // initializing any Onyx object. Never request a class-wide exemption.
    private static synchronized void prepareDisplay(){
        if(compatibility!=null)return;
        String[] methods={
            "getEpdToViewMatrix","mapToRawTouchPoint","mapFromRawTouchPoint",
            "mapToView","mapToEpd","getTouchWidth","getTouchHeight",
            "getMaxTouchPressure","getEpdWidth","getEpdHeight",
            "setStrokeColor","setStrokeWidth","setStrokeStyle","setPainterStyle",
            "getStrokeParameters","setStrokeParameters","setBrushRawDrawingEnabled",
            "setEraserRawDrawingEnabled","setScreenHandWritingPenState",
            "setScreenHandWritingRegionLimit","setScreenHandWritingRegionMode",
            "setScreenHandWritingRegionExclude","getPenState","isValidPenState",
            "startStroke","addStrokePoint","finishStroke","penUp","moveTo","lineTo",
            "quadTo","handwritingRepaint","postInvalidateWithUpdateMode",
            "invalidateWithUpdateMode","refreshScreen","byPass"
        };
        String[] signatures=new String[methods.length];
        for(int i=0;i<methods.length;i++){
            String name=methods[i];
            boolean viewUpdate=name.equals("postInvalidateWithUpdateMode")||
                name.equals("invalidateWithUpdateMode")||name.equals("refreshScreen");
            String owner=viewUpdate?"android/view/View":DISPLAY_HELPER.replace('.','/');
            signatures[i]="L"+owner+";->"+name+"(";
        }
        try{
            boolean accepted=org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions(signatures);
            compatibility=accepted?"Request accepted":"Request declined";
        }catch(RuntimeException|LinkageError e){compatibility=issue(e);}
    }
    @Override protected void attachBaseContext(android.content.Context base){
        super.attachBaseContext(base);
        prepareDisplay();
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        try{com.onyx.android.sdk.rx.RxManager.Builder.initAppContext(getApplicationContext());}
        catch(RuntimeException|LinkageError e){contextState=issue(e);}
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        paper=new Paper();
        setContentView(paper);
        menu=true;
        paper.post(()->{menu=false;options(null);});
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
        info.setText((previous==null?previousExit():previous.report()+"\n\n")+
            "BOOX display compatibility: "+compatibility+"\nSelect a brush to start a fresh page. Wait for ONYX TEST or ANDROID FALLBACK. Draw light to heavy to light. Compare before and after lift. Tap Results with a finger, or use Back.\n\nFailed mapping uses Android ink. The header shows the active mode. Pages are temporary.");
        controls.addView(info);
        if(previous==null){
            TextView trace=new TextView(this);
            trace.setTextColor(Color.BLACK);
            trace.setTextIsSelectable(true);
            controls.addView(trace);
            loadCrash(trace);
        }
        RadioGroup group=new RadioGroup(this);group.setOrientation(LinearLayout.HORIZONTAL);
        for(int i=0;i<3;i++){
            RadioButton b=new RadioButton(this);b.setId(100+i);b.setText(modes[i]);group.addView(b);
        }
        group.check(100+mode);controls.addView(group);
        TextView tip=new TextView(this);
        tip.setText("Fountain tests SDK pressure. Dynamic sends live widths. Sliders tune both finished pressure strokes and Dynamic preview. Use a finger on the top bar to switch pens without clearing.");
        controls.addView(tip);
        SeekBar lo=slider(controls,"Minimum",5,100,low),hi=slider(controls,"Maximum",10,150,high);
        SeekBar power=slider(controls,"Curve (100 = linear)",30,250,gamma),filter=slider(controls,"Smoothing",0,95,smooth);
        CheckBox protect=new CheckBox(this);protect.setText("Hold width near lift");protect.setChecked(guard);controls.addView(protect);
        ScrollView scroll=new ScrollView(this);
        scroll.addView(controls);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(previous==null?"Native Ink Lab 9":"Ink results")
            .setView(scroll).setNegativeButton("Exit",(d,i)->finish()).setCancelable(false).create();
        String[] labels={"Black   /   6 px","Red   /   16 px","Blue   /   32 px"};
        for(int i=0;i<labels.length;i++){
            int index=i;
            Button button=new Button(this);button.setText(labels[i]);
            button.setOnClickListener(v->{
                mode=group.getCheckedRadioButtonId()-100;
                low=lo.getProgress();high=Math.max(low,hi.getProgress());gamma=power.getProgress();smooth=filter.getProgress();guard=protect.isChecked();
                brush=index;dialog.dismiss();menu=false;
                paper.post(()->start());
            });
            controls.addView(button);
        }
        dialog.show();
    }
    int generation;
    void start(){
        if(menu||session!=null||isFinishing()||isDestroyed()||worker.isShutdown())return;
        int request=++generation;
        // Wait for all earlier closeRawDrawing calls before creating another helper.
        worker.execute(()->paper.post(()->{
            if(generation==request)openPage();
        }));
    }
    void openPage(){
        if(menu||session!=null||isFinishing()||isDestroyed()||!paper.hasWindowFocus()||paper.getWidth()<1||paper.getHeight()<1)return;
        if(paper.bitmap==null||paper.bitmap.getWidth()!=paper.getWidth()||
                paper.bitmap.getHeight()!=paper.getHeight())
            paper.bitmap=Bitmap.createBitmap(paper.getWidth(),paper.getHeight(),Bitmap.Config.ARGB_8888);
        paper.bitmap.eraseColor(Color.WHITE);
        Session s=new Session();session=s;paper.invalidate();
        try{
            s.probe();
            if(!s.mappingValid){
                s.android("Invalid mapping before open");
                return;
            }
            s.step="Create TouchHelper";
            s.sdk=TouchHelper.create(paper,TouchHelper.FEATURE_ALL_TOUCH_RENDER,s,false);
            worker.execute(s::open);
        }catch(RuntimeException|LinkageError e){s.fail(e);}
    }
    void stop(){
        generation++;
        Session old=session;session=null;
        if(old==null||worker.isShutdown())return;
        old.ready=false;
        paper.removeCallbacks(old.repaint);paper.removeCallbacks(old.push);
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
        boolean resultTap;
        Paper(){super(Main.this);text.setTextSize(16*getResources().getDisplayMetrics().scaledDensity);}
        @Override protected void onSizeChanged(int w,int h,int ow,int oh){
            super.onSizeChanged(w,h,ow,oh);
            if(session!=null)stop();
            if(!menu&&w>0&&h>0)post(()->start());
        }
        @Override protected void onDraw(Canvas c){
            c.drawColor(Color.WHITE);
            Session s=session;
            if(s==null)return;
            c.drawBitmap(bitmap,0,0,null);
            text.setColor(s.color);
            float cell=getWidth()/4f;
            text.setTextSize(Math.min(16*getResources().getDisplayMetrics().scaledDensity,cell/10));
            for(int i=0;i<4;i++){
                text.setColor(i==0?Color.BLACK:colors[i-1]);
                String name=i==0?(s.ready?(s.software?"Android":modes[mode])+" / Results":"Opening"):
                    (i-1==brush?"[ ":"")+new String[]{"Black 6","Red 16","Blue 32"}[i-1]+(i-1==brush?" ]":"");
                c.drawText(name,cell*i+10,text.getTextSize()*2,text);
            }
        }
        @Override public boolean onTouchEvent(MotionEvent event){
            Session s=session;
            if(s==null)return true;
            if(event.getPointerCount()<1){resultTap=false;return true;}
            int action=event.getActionMasked(),type=event.getToolType(0);
            if(type==MotionEvent.TOOL_TYPE_FINGER){
                float bar=56*getResources().getDisplayMetrics().density;
                if(action==MotionEvent.ACTION_DOWN)resultTap=event.getY()<bar;
                if(event.getPointerCount()>1||event.getY()>=bar||s.inStroke)resultTap=false;
                if(resultTap&&action==MotionEvent.ACTION_UP&&event.getEventTime()-event.getDownTime()<450)
                    {
                    resultTap=false;
                    int slot=Math.min(3,Math.max(0,(int)(event.getX()*4/getWidth())));
                    post(()->{if(session==s&&!s.inStroke){if(slot==0)options(s);else s.change(slot-1);}});
                }
                return true;
            }
            if(!s.ready)return true;
            if(action==MotionEvent.ACTION_DOWN)s.down++;
            if(action==MotionEvent.ACTION_UP)s.up++;
            if(action==MotionEvent.ACTION_MOVE)s.motion++;
            s.androidPeak=Math.max(s.androidPeak,event.getPressure());
            if(s.software){
                s.paintAndroid(event);
                invalidate();
                return true;
            }
            return true;
        }
    }
    static final class Sample {
        final float x,y,p;
        Sample(TouchPoint point){x=(float)point.getX();y=(float)point.getY();p=(float)point.getPressure();}
    }
    final class Session extends RawInputCallback {
        volatile int color=colors[brush],width=widths[brush];
        final Curve live=new Curve();
        volatile int updates,changes,errors;
        volatile float wanted;
        float applied;
        volatile boolean pending;
        final Runnable push=()->{
            pending=false;
            if(session!=this||!this.ready||this.software)return;
            float w=wanted;
            if(Math.abs(w-applied)<0.4f)return;
            try{this.sdk.setStrokeWidth(w);applied=w;updates++;}
            catch(RuntimeException|LinkageError e){errors++;}
        };
        void change(int index){
            if(!ready||inStroke)return;
            int w=widths[index],c=colors[index];
            paper.removeCallbacks(push);pending=false;
            try{
                if(!software){sdk.setStrokeWidth(w);sdk.setStrokeColor(c);}
                applied=w;width=w;color=c;brush=index;changes++;paper.invalidate();
            }catch(RuntimeException|LinkageError e){errors++;}
        }
        float compute(Curve curve,float pressure,int base){
            return curve.next(pressure,base,low,high,gamma,smooth,guard);
        }
        final Rect area=new Rect(0,0,paper.getWidth(),paper.getHeight());
        TouchHelper sdk;
        volatile boolean ready;
        boolean software,mappingValid,drawing;
        int androidStrokes;
        final Paint brushPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Canvas target;
        float lastX,lastY;
        void android(String why){
            software=true;
            status="Android fallback / "+why;
            mapping="Skipped";
            target=new Canvas(paper.bitmap);
            brushPaint.setStrokeWidth(width);
            brushPaint.setStrokeCap(Paint.Cap.ROUND);
            ready=true;
            paper.invalidate();
        }
        void segment(float x,float y){
            target.drawLine(lastX,lastY,x,y,brushPaint);
            lastX=x;lastY=y;
        }
        void paintAndroid(MotionEvent e){
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_CANCEL){drawing=false;return;}
            if(a==MotionEvent.ACTION_DOWN){
                drawing=true;
                brushPaint.setColor(e.getToolType(0)==MotionEvent.TOOL_TYPE_ERASER?Color.WHITE:color);
                lastX=e.getX();lastY=e.getY();
                target.drawPoint(lastX,lastY,brushPaint);
            }else if(drawing&&(a==MotionEvent.ACTION_MOVE||a==MotionEvent.ACTION_UP)){
                for(int i=0;i<e.getHistorySize();i++)segment(e.getHistoricalX(i),e.getHistoricalY(i));
                segment(e.getX(),e.getY());
                if(a==MotionEvent.ACTION_UP){drawing=false;androidStrokes++;}
            }
        }
        volatile String status="Opening";
        int active,starts,ends,moves,lists,points,eraseStarts,eraseEnds,eraseMoves,eraseLists,refresh,painted;
        int down,up,motion;
        float androidPeak,peak;
        final boolean skip=defaultRegion;
        volatile String mapping="pending";
        int positive,zero,inside;
        float minX=Float.POSITIVE_INFINITY,minY=minX,maxX=Float.NEGATIVE_INFINITY,maxY=maxX;
        final ArrayList<Sample> stream=new ArrayList<>();
        final ArrayList<Sample> batch=new ArrayList<>();
        float activeX,activeY,activeP;
        boolean hasActive;
        volatile boolean inStroke;
        int reductions,skipped,callbackErrors;
        static final int LIMIT=8192;
        volatile String step="Startup";
        String driver="",detected="Off",before="",after="",matrixApi="",pointApi="";
        String currentDriver(){
            try{
                Object device=Device.currentDevice();
                return Device.currentDeviceIndex()+" / "+(device==null?"null":device.getClass().getSimpleName());
            }catch(RuntimeException|LinkageError e){return issue(e);}
        }
        // Use ordinary public lookup, with no change to platform access restrictions.
        String inspect(boolean matrix){
            try{
                Class<?> helper=Class.forName(DISPLAY_HELPER);
                Method method=matrix?helper.getMethod("getEpdToViewMatrix"):
                    helper.getMethod("mapToRawTouchPoint",View.class,float[].class,float[].class);
                if(!Modifier.isStatic(method.getModifiers()))return "visible, non-static";
                if(matrix){
                    Object value=method.invoke(null);
                    if(value==null)return "visible, returned null";
                    if(!(value instanceof float[]))return "returned "+value.getClass().getSimpleName();
                    float[] data=(float[])value;
                    return data.length+" values"+(data.length<11?" (need 11)":" / scale "+data[9]+", "+data[10]);
                }
                float[] center={area.width()*.5f,area.height()*.5f};
                float[] out={Float.NaN,Float.NaN};
                method.invoke(null,paper,center,out);
                if(!Float.isFinite(out[0])||!Float.isFinite(out[1]))return "visible, no finite result";
                return "center -> "+Math.round(out[0])+", "+Math.round(out[1]);
            }catch(ClassNotFoundException e){return "Helper class unavailable";}
            catch(NoSuchMethodException e){return "Helper method unavailable";}
            catch(ReflectiveOperationException|RuntimeException|LinkageError e){return issue(e);}
        }
        void probe(){
            driver=currentDriver();
            before=mappingReport();
            if(redetect){
                try{
                    Object device=Device.detectDevice();
                    detected=device==null?"null":device.getClass().getSimpleName();
                }catch(RuntimeException|LinkageError e){detected=issue(e);}
                detected+=" / current "+currentDriver();
                after=mappingReport();
            }
            matrixApi=inspect(true);
            pointApi=inspect(false);
        }
        String mappingReport(){
            mappingValid=false;
            RectF raw=null;
            String result;
            try{
                raw=EpdController.mapToRawTouchPoint(paper,new RectF(area));
                result=raw==null?"null area":Math.round(raw.width())+" x "+Math.round(raw.height());
            }catch(RuntimeException|LinkageError e){result=issue(e);}
            try{
                Matrix transform=EpdController.getRawTouchPointToScreenMatrix();
                if(transform==null)return result+" / no matrix";
                if(!transform.invert(new Matrix()))return result+" / singular matrix";
                if(raw==null)return result+" / matrix present";
                RectF back=new RectF();
                transform.mapRect(back,raw);
                mappingValid=raw.width()>0&&raw.height()>0&&back.width()>0&&back.height()>0&&
                    Float.isFinite(back.width())&&Float.isFinite(back.height());
                return result+" / back "+Math.round(back.width())+" x "+Math.round(back.height());
            }catch(RuntimeException|LinkageError e){return result+" / "+issue(e);}
        }
        void open(){
            if(session!=this)return;
            try{
                step="Brush";
                sdk.setStrokeWidth(width);
                sdk.enableFingerTouch(false);
                sdk.onlyEnableFingerTouch(false);
                sdk.setStrokeColor(color);
                step="Area";
                if(!skip)sdk.setLimitRect(area,new ArrayList<Rect>());
                step="Open raw";
                sdk.openRawDrawing();
                sdk.setStrokeStyle(mode==1?TouchHelper.STROKE_STYLE_FOUNTAIN:TouchHelper.STROKE_STYLE_PENCIL);
                sdk.setStrokeWidth(width);
                sdk.setStrokeColor(color);
                sdk.setRawDrawingRenderEnabled(false);
                step="Enable";
                sdk.setRawDrawingEnabled(true);
                step="Reader state";
                mapping=mappingReport();
                status="Created / input / render   "+sdk.isRawDrawingCreated()+" / "+sdk.isRawDrawingInputEnabled()+" / "+sdk.isRawDrawingRenderEnabled();
                step="Input";
                paper.post(()->{if(session==this){ready=true;paper.invalidate();}});
            }catch(RuntimeException|LinkageError e){fail(e);}
        }
        void fail(Throwable e){
            status=step+" / "+issue(e);
            paper.post(()->{if(session==this)options(this);});
        }
        void add(ArrayList<Sample> dest,TouchPoint p){
            if(session!=this||!inStroke||p==null)return;
            Sample q=new Sample(p);
            if(mode==2&&dest==stream&&!erasing&&q.p>0){
                wanted=compute(live,q.p,width);
                if(!pending){pending=true;paper.postDelayed(push,8);}
            }
            if(!Float.isFinite(q.x)||!Float.isFinite(q.y))return;
            if(dest.size()>=LIMIT){
                for(int i=1;i<LIMIT/2;i++)dest.set(i,dest.get(i*2));
                dest.subList(LIMIT/2,LIMIT).clear();
                reductions++;
            }
            dest.add(q);peak=Math.max(peak,q.p);
        }
        boolean erasing; void begin(TouchPoint p,boolean erase){if(session!=this)return;erasing=erase;live.filtered=-1;inStroke=true;stream.clear();batch.clear();add(stream,p);}
        void receive(TouchPointList l){
            if(session!=this||!inStroke||l==null)return;
            try{
                java.util.List<TouchPoint> input=l.getPoints();
                if(input==null)return;
                int n=input.size();
                points+=n;
                // Only retain the SDK list if the move stream is missing samples.
                if(n<=stream.size()+1&&stream.size()>1)return;
                batch.clear();
                int stride=1+Math.max(0,n-1)/LIMIT;
                for(int i=0;i<n;i+=stride)add(batch,input.get(i));
                if(n>1&&(n-1)%stride!=0)add(batch,input.get(n-1));
                if(stride>1)reductions++;
            }catch(RuntimeException e){batch.clear();callbackErrors++;}
        }
        void finishLine(TouchPoint p,boolean erase){
            if(session!=this||!inStroke){skipped++;return;}
            add(stream,p);
            inStroke=false;
            ArrayList<Sample> path=new ArrayList<>(batch.size()>=2&&batch.size()>=stream.size()-2?batch:stream);
            stream.clear();batch.clear();
            if(mode==2&&!erase){
                wanted=compute(new Curve(),2048,width);
                if(!pending){pending=true;paper.post(push);}
            }
            if(path.isEmpty())return;
            final int color=this.color,width=this.width;
            paper.post(()->{
                if(session!=this)return;
                Canvas c=new Canvas(paper.bitmap);
                Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
                pen.setColor(erase?Color.WHITE:color);pen.setStrokeCap(Paint.Cap.ROUND);
                pen.setStrokeWidth(erase?width*3:width);
                Curve finalCurve=new Curve();
                Sample prev=path.get(0);
                if(!erase&&mode!=0)pen.setStrokeWidth(compute(finalCurve,prev.p,width));
                c.drawPoint(prev.x,prev.y,pen);
                for(int j=1;j<path.size();j++){Sample q=path.get(j);if(!erase&&mode!=0)pen.setStrokeWidth(compute(finalCurve,q.p,width));c.drawLine(prev.x,prev.y,q.x,q.y,pen);prev=q;}
                painted++;paper.invalidate();
            });
        }
        @Override public synchronized void onPenActive(TouchPoint p){if(session!=this)return;active++;if(p!=null){hasActive=true;activeX=(float)p.getX();activeY=(float)p.getY();activeP=(float)p.getPressure();peak=Math.max(peak,activeP);
                if(activeP>0){
                    positive++;
                    if(activeX==0&&activeY==0)zero++;
                    if(activeX>0&&activeY>0&&activeX<area.width()&&activeY<area.height())inside++;
                    minX=Math.min(minX,activeX);maxX=Math.max(maxX,activeX);
                    minY=Math.min(minY,activeY);maxY=Math.max(maxY,activeY);
                }}}
        @Override public synchronized void onBeginRawDrawing(boolean b,TouchPoint p){starts++;begin(p,false);}
        @Override public synchronized void onRawDrawingTouchPointMoveReceived(TouchPoint p){moves++;add(stream,p);}
        @Override public synchronized void onRawDrawingTouchPointListReceived(TouchPointList l){lists++;receive(l);}
        @Override public synchronized void onEndRawDrawing(boolean b,TouchPoint p){ends++;finishLine(p,false);}
        @Override public synchronized void onBeginRawErasing(boolean b,TouchPoint p){eraseStarts++;begin(p,true);}
        @Override public synchronized void onRawErasingTouchPointMoveReceived(TouchPoint p){eraseMoves++;add(stream,p);}
        @Override public synchronized void onRawErasingTouchPointListReceived(TouchPointList l){eraseLists++;receive(l);}
        @Override public synchronized void onEndRawErasing(boolean b,TouchPoint p){eraseEnds++;finishLine(p,true);}
        @Override public synchronized void onPenUpRefresh(RectF region){
            if(session!=this)return;
            refresh++;
            paper.removeCallbacks(repaint);
            paper.postDelayed(repaint,120);
        }
        final Runnable repaint=()->{
            if(session==this&&!inStroke)try{EpdController.invalidate(paper,UpdateMode.GU);}
            catch(RuntimeException|LinkageError e){paper.invalidate();}
        };
        synchronized String report(){
            return "Lab 9 / "+modes[mode]+" / width calls "+updates+" / switches "+changes+" / errors "+errors+"\nRaw only"+" / context "+contextState+"   /   "+(skip?"SDK default":"Full rect")+
                "\nDriver "+driver+"\nRepeat "+detected+
                "\nSDM helper matrix: "+matrixApi+"\nSDM helper map: "+pointApi+
                "\nBefore pen "+before+(after.isEmpty()?"":"\nAfter detection "+after)+
                "\nAfter open "+mapping+
                "\nPressure > 0: "+positive+"   at origin "+zero+"   inside "+inside+
                (positive==0?"":"\nPressed X "+Math.round(minX)+" to "+Math.round(maxX)+"   Y "+Math.round(minY)+" to "+Math.round(maxY))+
                "\n"+status+"\n"+area.width()+" x "+area.height()+" px   /   "+width+" px brush"+
                "\nOnyx active "+active+"   /   peak pressure "+peak+
                "\nLast active XY "+(!hasActive?"none":Math.round(activeX)+", "+Math.round(activeY))+
                "\nStarts "+starts+"   moves "+moves+"   ends "+ends+
                "\nLists "+lists+"   points "+points+"   refresh "+refresh+
                "\nEraser starts / moves / lists / ends  "+eraseStarts+" / "+eraseMoves+" / "+eraseLists+" / "+eraseEnds+
                "\nReduced / ignored ends / list errors "+reductions+" / "+skipped+" / "+callbackErrors+"\nOnyx bitmap strokes "+painted+" / Android ink "+androidStrokes+
                "\nAndroid down / moves / up  "+down+" / "+motion+" / "+up+
                "\nAndroid peak pressure "+String.format(Locale.US,"%.3f",androidPeak);
        }
    }
}
