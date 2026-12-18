package lab.preview;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Offline instrument. No account, transport, camera data or external storage permissions. */
public final class Lab extends Activity {
    private static final int INK=0xff132742, TEAL=0xff00695e, MUTED=0xff465d75;
    private static final String PROCESS=UUID.randomUUID().toString();
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private SharedPreferences state;
    private LinearLayout body;
    private ScrollView scroll;
    private TextView status;
    private volatile int generation;
    private boolean running;
    private String selection;
    private static final String[] SOURCES={"Xiaomi Home","Other viewer"};
    private static final String[] GRIDS={"Hour grid","Clip grid"};
    private static final String[] VISITS={"First visit","Reopen","After restart"};
    private final List<PointF> markers=new ArrayList<>();
    private final StringBuilder rows=new StringBuilder();

    private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
    private int width() { return Math.max(dp(260), getResources().getDisplayMetrics().widthPixels-dp(40)); }
    private void ui(int gen,Runnable task) {
        runOnUiThread(()->{ if(gen==generation && !isFinishing() && !isDestroyed()) task.run(); });
    }
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        state=getSharedPreferences("results",MODE_PRIVATE);
        if(saved!=null) selection=saved.getString("selection");
        home();
        if(state.contains("pending") && !PROCESS.equals(state.getString("pending",""))) {
            state.edit().remove("pending").apply();
            begin("Checking files after process restart");
            readAgain(generation);
        }
    }
    @Override public void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("selection",selection);
    }
    private void reset() {
        generation++;

        running=false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    @Override public void onStop() {
        if(running) {
            reset();
            home();
            status.setText("Stopped when the app left the foreground. Previous results retained.");
        }
        super.onStop();
    }
    @Override public void onDestroy() { reset(); io.shutdownNow(); super.onDestroy(); }
    private void page(String title) {
        LinearLayout root=new LinearLayout(this);
        root.setBackgroundColor(0xfff3f7fa);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setOnApplyWindowInsetsListener((v,in)->{
            v.setPadding(dp(18)+in.getSystemWindowInsetLeft(),dp(10)+in.getSystemWindowInsetTop(),
                dp(18)+in.getSystemWindowInsetRight(),in.getSystemWindowInsetBottom()+dp(8));
            return in;
        });
        TextView top=text(title,23,INK);
        top.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(top);
        status=text("",14,TEAL);
        root.addView(status);
        scroll=new ScrollView(this);
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1f));
        if(running) root.addView(button("Stop",()->{reset(); home();}));
        setContentView(root);
    }
    private TextView text(String s,int size,int color) {
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setPadding(0,dp(5),0,dp(7)); t.setLineSpacing(0,1.1f);
        return t;
    }
    private void note(String s) { body.addView(text(s,15,MUTED)); }
    private Button button(String title,Runnable action) {
        Button b=new Button(this);
        b.setText(title); b.setAllCaps(false); b.setTextColor(Color.WHITE);
        b.setMinHeight(dp(48));
        android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();
        shape.setColor(TEAL);shape.setCornerRadius(dp(14));b.setBackground(shape);
        b.setOnClickListener(v->action.run());
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.setMargins(0,dp(6),0,dp(8));
        b.setLayoutParams(params);
        return b;
    }
    private Spinner choices(String... labels) {
        Spinner spinner=new Spinner(this);
        spinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,labels));
        spinner.setMinimumHeight(dp(48));
        body.addView(spinner);
        return spinner;
    }
    private void home() {
        page("Preview Lab");
        status.setText("RESEARCH   /   OFFLINE   /   01");
        note("Time 24 hour tiles, 60 clips, a warm reopen, scrolling and a disk reload on this phone. Synthetic pictures only. Camera speed is excluded.");
        body.addView(button("Run phone tests",this::phone));
        if(state.contains("pending")) note("Disk survival will be checked once on the next new app process.");
        body.addView(text("Compare a real screen",19,INK));
        note("Choose a local screen recording, 1–20 s. Start at the empty grid, keep it still and end with pictures loaded for at least half a second. Images stay in memory.");
        Spinner source=choices(SOURCES), grid=choices(GRIDS), visit=choices(VISITS);
        body.addView(button("Choose a recording",()->pick(
            source.getSelectedItem()+" · "+grid.getSelectedItem()+" · "+visit.getSelectedItem())));
        body.addView(button("Explore session and queue costs",this::model));
        String report=report();
        if(!report.isEmpty()) {
            body.addView(text("Results",19,INK));
            body.addView(button("Copy timing report",()->{
                getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Preview Lab",report()));
                status.setText("Copied timings only");
            }));
            note(report);
        }
    }
    private String report() {
        StringBuilder s=new StringBuilder();
        List<String> keys=new ArrayList<>(Arrays.asList("phone","restart"));
        for(String source:SOURCES) for(String grid:GRIDS) for(String visit:VISITS)
            keys.add(source+" · "+grid+" · "+visit);
        keys.add("model");
        for(String k:keys)
            if(state.contains(k)) s.append(state.getString(k,"")).append("\n\n");
        return s.length()==0?"":"Preview Lab 0.1 · API "+Build.VERSION.SDK_INT+"\n\n"+s.toString().trim();
    }
    private void begin(String title) {
        reset(); running=true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        page(title);
    }
    private void done(String key,String result) {
        state.edit().putString(key,result).apply();
        reset(); home(); status.setText("Complete · scroll down for results");
        TextView latest=text(result,15,INK);
        body.addView(latest,0);
    }
    private void fail(String problem) {
        reset(); home(); status.setText(problem);
    }
    private void background(int gen,Callable<Void> job) {
        io.execute(()->{
            if(gen!=generation) return;
            try { job.call(); }
            catch(Exception e) { ui(gen,()->fail("Could not read this sample. Previous results retained.")); }
        });
    }
    private void model() {
        page("Session model");
        status.setText("Illustrative simulation only");
        note("Adjust setup and per-picture costs. After nine tiles the simulated viewer jumps to the last nine. No network, drawing, loss or cache delay is included.");
        TextView legend=text("",15,INK);
        body.addView(legend);
        SeekBar setup=new SeekBar(this),picture=new SeekBar(this);
        setup.setMax(500); setup.setProgress(100);
        picture.setMax(499); picture.setProgress(49);
        body.addView(setup);body.addView(picture);
        TextView result=text("",15,INK);
        Runnable calc=()->{
            int a=setup.getProgress(), b=picture.getProgress()+1;
            String params="Setup "+a+" ms · picture "+b+" ms";
            legend.setText(params);
            StringBuilder s=new StringBuilder("Virtual time · assumed "+params+"\n");
            for(int size:new int[]{24,60}) for(int mode=0;mode<3;mode++)
                s.append("\n").append(Experiment.model(size,a,b,mode!=0,mode==2)).append("\n");
            result.setText(s.toString());
        };
        for(SeekBar bar:new SeekBar[]{setup,picture}) bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar v,int x,boolean user){calc.run();}
            public void onStartTrackingTouch(SeekBar v){}
            public void onStopTrackingTouch(SeekBar v){}
        });
        calc.run();
        body.addView(button("Keep scenario and return",()->done("model",result.getText().toString())));
        body.addView(result);
    }
    private File tile(int i) {return new File(getCacheDir(),"fixture-"+i+".jpg");}
    private void phone() {
        begin("Preparing fixtures");
        rows.setLength(0);
        state.edit().remove("pending").remove("restart").apply();
        int gen=generation;
        status.setText("Creating 60 synthetic images · excluded from timing");
        background(gen,()->{
            Random r=new Random(129);
            int[] pixels=new int[640*360];
            for(int i=0;i<60 && gen==generation;i++) {
                for(int j=0;j<pixels.length;j++) {
                    int x=j%640,y=j/640,d=r.nextInt(28);
                    pixels[j]=Color.rgb((x/4+i*4+d)%255, (y/2+62+d)%255, (x/6+y/6+55+d)%255);
                }
                Bitmap b=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888);
                b.setPixels(pixels,0,640,0,0,640,360);
                Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);p.setTextSize(92);p.setColor(Color.WHITE);
                new Canvas(b).drawText(""+(i+1),40,300,p);
                try(FileOutputStream out=new FileOutputStream(tile(i))) {
                    if(!b.compress(Bitmap.CompressFormat.JPEG,85,out)) throw new IOException();
                } finally { b.recycle(); }
            }
            if(generation!=gen) return null;
            long micros=replay();
            ui(gen,()->{
                rows.append("Synthetic RDT 5 · nine replies reassembled in ").append(micros)
                    .append(" µs total, transport excluded\n");
                grid(gen,0,null);
            });
            return null;
        });
    }
    private Bitmap decode(int i) throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options();opts.inSampleSize=2;
        Bitmap b=BitmapFactory.decodeFile(tile(i).getPath(),opts);
        if(b==null || b.getWidth()!=320 || b.getHeight()!=180) throw new IOException();
        return b;
    }
    private long replay() throws IOException {
        long nanos=0;
        for(int i=0;i<9;i++) {
            byte[] jpeg=java.nio.file.Files.readAllBytes(tile(i).toPath());
            byte[] fixture=java.nio.ByteBuffer.allocate(12+jpeg.length)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(Experiment.PICTURE)
                .putInt(jpeg.length).putInt(0).put(jpeg).array();
            long start=SystemClock.elapsedRealtimeNanos();
            Experiment.Reply reply=new Experiment.Reply(Experiment.PICTURE);
            for(int pos=0;pos<fixture.length;pos+=2048)
                reply.accept(Arrays.copyOfRange(fixture,pos,Math.min(fixture.length,pos+2048)));
            byte[] reassembled=reply.finish();
            nanos+=SystemClock.elapsedRealtimeNanos()-start;
            if(!Arrays.equals(jpeg,reassembled)) throw new IOException();
        }
        return nanos/1000;
    }
    private void readAgain(int gen) {
        long start=SystemClock.elapsedRealtime();
        background(gen,()->{
            int hits=0;
            for(int i=0;i<60 && generation==gen;i++) {
                try { decode(i).recycle(); hits++; } catch(IOException e) { /* cache eviction */ }
            }
            final int count=hits;
            long ms=SystemClock.elapsedRealtime()-start;
            ui(gen,()->done("restart","New process"+
                " · disk decode "+count+"/60 in "+ms+" ms"));
            return null;
        });
    }
    private void grid(int gen,int phase,Bitmap[] cached) {
        if(generation!=gen) return;
        final int count=phase==0?24:60;
        final String label=new String[]{"Day · disk","Hour · disk","Hour · memory","Hour · disk again"}[phase];
        long start=SystemClock.elapsedRealtime();
        page(label);
        status.setText("Measuring grid draws");
        Bitmap[] batch=cached==null?new Bitmap[count]:cached;

        ImageView[] views=new ImageView[count];
        for(int i=0;i<count;i+=3) {
            LinearLayout row=new LinearLayout(this);body.addView(row);
            for(int k=i;k<i+3;k++) {
                ImageView v=new ImageView(this);
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setBackgroundColor(0xffdae2ea);
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(0,width()*3/16,1);
                size.setMargins(dp(2),dp(2),dp(2),dp(2));row.addView(v,size);views[k]=v;
            }
        }
        final int[] bound={0};
        View gridView=body;
        getWindow().getDecorView().getViewTreeObserver().addOnDrawListener(new ViewTreeObserver.OnDrawListener(){
            int drawn=0;
            long first=-1,ninth=-1;
            public void onDraw(){
                if(gen!=generation || gridView!=body || drawn==bound[0]) return;
                long ms=SystemClock.elapsedRealtime()-start;
                drawn=bound[0];
                if(first<0) first=ms;
                if(drawn>=9 && ninth<0) ninth=ms;
                if(drawn==count) {
                    rows.append(label).append(" · ").append(first).append(" / ").append(ninth)
                        .append(" / ").append(ms).append(" ms\n");
                    getWindow().getDecorView().post(()->{
                        ViewTreeObserver observer=getWindow().getDecorView().getViewTreeObserver();
                        if(observer.isAlive()) observer.removeOnDrawListener(this);
                        if(gen!=generation) return;
                        if(phase==1) measureScroll(gen,()->grid(gen,2,batch));
                        else if(phase==3) {
                            state.edit().putString("pending",PROCESS).apply();
                            done("phone","Synthetic phone grid · first / nine / all bound by draw\n"+rows);
                        } else grid(gen,phase+1,null);
                    });
                }
            }
        });
        if(cached!=null) {
            for(int i=0;i<count;i++) views[i].setImageBitmap(batch[i]);
            bound[0]=count;
        } else background(gen,()->{
            for(int i=0;i<count && gen==generation;i++) {
                final int index=i;
                Bitmap bmp=decode(index);
                ui(gen,()->{
                    batch[index]=bmp;
                    views[index].setImageBitmap(bmp);
                    bound[0]++;
                });
            }
            return null;
        });
    }
    private void measureScroll(int gen,Runnable after) {
        status.setText("Scrolling the loaded grid");
        int distance=Math.max(0,body.getHeight()-scroll.getHeight());
        if(distance==0) { rows.append("Scroll unavailable\n"); after.run(); return; }
        Choreographer.getInstance().postFrameCallback(new Choreographer.FrameCallback() {
            long start,last,worst;
            int frames,over;
            public void doFrame(long t) {
                if(generation!=gen) return;
                if(start==0) start=t;
                if(last>0) { long dt=t-last;worst=Math.max(worst,dt);frames++;if(dt>32000000L)over++; }
                last=t;
                double f=Math.min(1,(t-start)/1600000000.0);
                scroll.scrollTo(0,(int)(distance*(1-Math.abs(2*f-1))));
                if(f<1) Choreographer.getInstance().postFrameCallback(this);
                else {
                    rows.append("Scroll callbacks >32 ms ").append(over).append('/').append(frames)
                        .append(" · max ").append(worst/1000000).append(" ms\n");
                    after.run();
                }
            }
        });
    }
    private void pick(String label) {
        selection=label;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("video/*")
            .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY,true);
        try { startActivityForResult(intent,8); }
        catch(ActivityNotFoundException e) { status.setText("No local picker available"); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request!=8 || result!=RESULT_OK || selection==null || data==null) return;
        Uri uri=data.getData();
        if(uri==null || !"content".equals(uri.getScheme())) return;
        begin("Reading end frame");
        int gen=generation;
        background(gen,()->{
            MediaMetadataRetriever media=new MediaMetadataRetriever();
            try {
                media.setDataSource(this,uri);
                long length=Long.parseLong(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                if(length<1000 || length>20000) {
                    ui(gen,()->fail("Choose a clip between 1 and 20 seconds."));return null;
                }
                int last=(int)((length-100)/100);
                Bitmap end=frame(media,last);
                ui(gen,()->calibrate(uri,end,last));
            } finally {media.release();}
            return null;
        });
    }
    private Bitmap frame(MediaMetadataRetriever media,int sample) throws IOException {
        Bitmap b=media.getScaledFrameAtTime(sample*100000L,MediaMetadataRetriever.OPTION_CLOSEST,480,800);
        if(b==null) throw new IOException();
        return b;
    }
    private void mark(PointF point,Bitmap overlay,ImageView target) {
        markers.add(point);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);
        new Canvas(overlay).drawCircle(point.x,point.y,10,p);
        p.setStrokeWidth(1);p.setColor(INK);
        new Canvas(overlay).drawCircle(point.x,point.y,13,p);
        target.invalidate();
        status.setText(markers.size()+" selected · check centers below");
    }
    private void calibrate(Uri uri,Bitmap end,int last) {
        markers.clear();
        page(selection);
        status.setText("Tap the centers of loaded pictures on this last frame");
        note("For a regular grid, tap the centers of the top left and bottom right pictures. Then set columns and rows below. Or tap individual pictures. Avoid clocks and text.");
        ImageView target=new ImageView(this);
        target.setAdjustViewBounds(true);
        target.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap marked=end.copy(Bitmap.Config.ARGB_8888,true);
        if(marked==null) { fail("Cannot annotate this frame");return; }
        target.setImageBitmap(marked);
        target.setContentDescription("Final frame · tap thumbnail centers");
        target.setOnTouchListener((v,e)->{
            if(e.getAction()==MotionEvent.ACTION_UP && markers.size()<60) {
                target.performClick();
                Matrix inv=new Matrix();
                if(!target.getImageMatrix().invert(inv)) return true;
                float[] pt={e.getX(),e.getY()};inv.mapPoints(pt);
                float x=pt[0], y=pt[1];
                if(x<10 || y<10 || x>=end.getWidth()-10 || y>=end.getHeight()-10) return true;
                for(PointF m:markers) if(Math.hypot(x-m.x,y-m.y)<18) return true;
                mark(new PointF(x,y),marked,target);
            }
            return true;
        });
        body.addView(target,new LinearLayout.LayoutParams(-1,-2));
        Spinner columns=choices("2 columns","3 columns","4 columns","5 columns");
        columns.setSelection(1);
        String[] counts=new String[19];
        for(int r=0;r<counts.length;r++) counts[r]=(r+2)+" rows";
        Spinner lines=choices(counts);
        lines.setSelection(1);
        body.addView(button("Mark grid from two corners",()->{
            if(markers.size()!=2) {status.setText("Mark only the two opposite centers to fill a grid.");return;}
            int cols=columns.getSelectedItemPosition()+2, n=lines.getSelectedItemPosition()+2;
            PointF a=markers.get(0),b=markers.get(1);
            float[][] points=Experiment.centers(a.x,a.y,b.x,b.y,cols,n);
            if(points.length==0) {status.setText("Check corner order, spacing and count (60 maximum).");return;}
            markers.clear();
            for(float[] pt:points) mark(new PointF(pt[0],pt[1]),marked,target);
            scroll.scrollTo(0,0);
        }));
        body.addView(button("Analyze selected tiles",()->{
            if(markers.isEmpty()) {status.setText("Choose one or more tiles first");return;}
            analyze(uri,last,end.getWidth(),end.getHeight(),new ArrayList<>(markers));
        }));
        body.addView(button("Reset marks",()->calibrate(uri,end,last)));
    }
    private void analyze(Uri uri,int last,int w,int h,List<PointF> points) {
        begin("Measuring changes");
        status.setText("Sampling locally at 100 ms intervals");
        int gen=generation;
        String name=selection;
        background(gen,()->{
            MediaMetadataRetriever media=new MediaMetadataRetriever();
            try {
                media.setDataSource(this,uri);
                int[][][] patches=new int[points.size()][last+1][144];
                for(int i=0;i<=last;i++) {
                    if(generation!=gen) return null;
                    Bitmap b=frame(media,i);
                    try {
                        if(b.getWidth()!=w || b.getHeight()!=h) throw new IOException();
                        for(int j=0;j<points.size();j++) {
                            PointF p=points.get(j);
                            b.getPixels(patches[j][i],0,12,(int)p.x-6,(int)p.y-6,12,12);
                        }
                    } finally {b.recycle();}
                    int percent=i*100/last;
                    ui(gen,()->status.setText("Sampling locally · "+percent+"%"));
                }
                int[] times=new int[points.size()];
                for(int j=0;j<times.length;j++) {
                    int i=Experiment.settle(patches[j]); times[j]=i<0?-1:i*100;
                }
                ui(gen,()->done(name,name+" · visual estimate · 100 ms samples\n"+
                    Experiment.observations(times)+"\nBaseline is clip start. Offscreen tiles and network activity unknown."));
            } finally {media.release();}
            return null;
        });
    }
}
