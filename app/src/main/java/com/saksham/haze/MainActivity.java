
package com.saksham.haze;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.media.MediaMetadataRetriever;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;



public class MainActivity extends Activity {
    private static final int[] DEFAULT_PALETTE={0xff222224,0xff303034,0xff7c788c,0xffc6c1d2};
    private int[] chosenPalette=DEFAULT_PALETTE.clone();
    private boolean customPalette=false;
    private boolean glassEffect=true;
    private String chromeKey="";
    private int BG=0xff222224, PANEL=0xff303034, CARD=0xff353439, LINE=0xff444249,
            LAV=0xff7c788c, CHARCOAL=0xff383838,
            TEXT=0xfff1eff2, MUTED=0xffaaa7b1, SOFT=0xffc6c1d2,
            ON_ACCENT=0xfff1eff2, ON_HIGHLIGHT=0xff302c38;
    private static final String[] PALETTE_KEYS={"palette_bg","palette_surface","palette_accent","palette_highlight"};
    static final int IMPORT=181; private PlaybackService player; private boolean bound=false,importing=false;
    private LinearLayout root,header,body,mini,nav,browseBody,playerBody;private ScrollView scroll;private TextView miniTitle,miniArtist,miniTime,nowTime,nowDuration;private SeekBar miniSeek,seek;
    private boolean userSeeking=false;private String tab="Home",query="",artRequested="";private String librarySection="Overview",libraryGroup=null;
    private boolean recentAdded=false;
    private int playerLayoutMode=-1;
    // UI preferences are separate from the persisted music collection.
    private SharedPreferences uiPrefs;
    private boolean keepScreenAwake=false;
    private final android.util.LruCache<String,Bitmap> homeArtCache=new android.util.LruCache<String,Bitmap>(6*1024*1024){
        @Override protected int sizeOf(String key,Bitmap value){return Math.max(1,value.getByteCount());}
    };
    private final HashMap<String,ArrayList<Art>> waitingHomeArt=new HashMap<>();
    private final HashSet<String> missingHomeArt=new HashSet<>();
    private final Handler handler=new Handler(Looper.getMainLooper());private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Runnable serviceListener=()->{if(player!=null){String error=player.takeError();if(error!=null)message(error);refresh();requestArtwork();}};
    private final Runnable tick=new Runnable(){public void run(){updateProgress();handler.postDelayed(this,350);}};
    private final ServiceConnection connection=new ServiceConnection(){
        public void onServiceConnected(ComponentName n,IBinder b){player=((PlaybackService.LocalBinder)b).getService();bound=true;player.addListener(serviceListener);refresh();requestArtwork();}
        public void onServiceDisconnected(ComponentName n){bound=false;player=null;refresh();}

    };
    private void importFolder(){accessDeviceStorage();}
    @Override public void onCreate(Bundle state){
        super.onCreate(state);setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        uiPrefs=getSharedPreferences("lavender_ui_settings",MODE_PRIVATE);
        loadPalette();
        glassEffect=uiPrefs.getBoolean("glass_effect",true);
        keepScreenAwake=uiPrefs.getBoolean("keep_screen_awake",false);
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        root=column();root.setBackgroundColor(BG);setContentView(root);
        root.setOnApplyWindowInsetsListener((v,insets)->{
            if(Build.VERSION.SDK_INT>=30){android.graphics.Insets b=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(b.left,b.top,b.right,b.bottom);}
            else v.setPadding(insets.getSystemWindowInsetLeft(),insets.getSystemWindowInsetTop(),insets.getSystemWindowInsetRight(),insets.getSystemWindowInsetBottom());
            return insets;
        });root.requestApplyInsets();
        header=row();header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(18),dp(10),dp(18),dp(10));root.addView(header,lp(-1,60));
        scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);scroll.setVerticalScrollBarEnabled(false);body=column();body.setPadding(dp(18),dp(4),dp(18),dp(18));scroll.addView(body,new ScrollView.LayoutParams(-1,-2));root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        browseBody=body;
        playerBody=column();playerBody.setPadding(dp(16),dp(2),dp(16),dp(8));
        playerBody.setVisibility(View.GONE);
        root.addView(playerBody,new LinearLayout.LayoutParams(-1,0,1));
        playerBody.addOnLayoutChangeListener((view,l,t,r,b,ol,ot,or,ob)->{
            if("Home".equals(tab)&&r>l&&b>t&&(r-l!=or-ol||b-t!=ob-ot)){
                int mode=calculatePlayerMode();
                if(mode!=playerLayoutMode)playerBody.post(()->{
                    if("Home".equals(tab)&&calculatePlayerMode()!=playerLayoutMode)refresh();
                });
            }
        });
        mini=column();mini.setPadding(dp(13),dp(8),dp(13),0);root.addView(mini,lp(-1,-2));
        nav=row();nav.setGravity(Gravity.CENTER);nav.setBackgroundColor(themeSurface(0xff29282c,.0f));nav.setPadding(dp(5),dp(5),dp(5),dp(4));root.addView(nav,lp(-1,66));
        if(state!=null){
            tab=validTab(state.getString("tab","Home"));query=state.getString("query","");
            librarySection=state.getString("librarySection","Overview");libraryGroup=state.getString("libraryGroup");
            recentAdded=state.getBoolean("recentAdded");
        }
        refresh();bindService(new Intent(this,PlaybackService.class),connection,BIND_AUTO_CREATE);handler.post(tick);
    }
    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);state.putString("tab",tab);state.putString("query",query);
        state.putString("librarySection",librarySection);state.putString("libraryGroup",libraryGroup);
        state.putBoolean("recentAdded",recentAdded);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration c){super.onConfigurationChanged(c);refresh();}
    @Override protected void onDestroy(){closeImporter();handler.removeCallbacksAndMessages(null);if(player!=null)player.removeListener(serviceListener);if(bound)unbindService(connection);io.shutdownNow();super.onDestroy();}
    private int dp(float v){return (int)(getResources().getDisplayMetrics().density*v+.5f);}
    private LinearLayout.LayoutParams lp(int w,int h){return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h));}
    private LinearLayout.LayoutParams weight(float w,int h){return new LinearLayout.LayoutParams(0,h<0?h:dp(h),w);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.HORIZONTAL);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private TextView text(String s,float size,int color,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);t.setIncludeFontPadding(false);if(bold)t.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));t.setLineSpacing(dp(1),1f);return t;}
    private TextView heading(String s,float size){TextView t=text(s,size,TEXT,true);t.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));t.setLetterSpacing(-.035f);return t;}
    private GradientDrawable solidBackground(int color,float r){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(r));return d;
    }
    private GradientDrawable solidBorder(int color,float r,int stroke){
        GradientDrawable d=solidBackground(color,r);d.setStroke(dp(1),stroke);return d;
    }
    private GradientDrawable bg(int color,float r){
        if(glassEffect&&(color==PANEL||color==CARD))return glassPanel(color,r,LINE);
        return solidBackground(color,r);
    }
    private GradientDrawable bordered(int color,float r,int stroke){
        if(glassEffect&&(color==PANEL||color==CARD))return glassPanel(color,r,stroke);
        return solidBorder(color,r,stroke);
    }

    // Glassmorphism uses transparent gradients over a soft, static ambient
    // backdrop. It does not apply an expensive blur to text or album artwork.
    private int alphaColor(int color,int alpha){
        return Color.argb(Math.max(0,Math.min(255,alpha)),Color.red(color),Color.green(color),Color.blue(color));
    }
    private boolean allowGlassTransparency(){
        // Avoid transparency if the user's chosen palette is close to minimum contrast.
        return contrast(TEXT,BG)>5.2&&contrast(TEXT,PANEL)>5.2;
    }
    private GradientDrawable glassPanel(int color,float radius,int line){
        boolean transparent=allowGlassTransparency();
        int top=safeSurface(mixColor(color,Color.WHITE,readableOn(BG)==Color.WHITE?.11f:.32f),BG,TEXT);
        int middle=safeSurface(mixColor(color,chosenPalette[2],.055f),BG,TEXT);
        int bottom=safeSurface(mixColor(color,BG,.15f),BG,TEXT);
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{
                alphaColor(top,transparent?229:255),
                alphaColor(middle,transparent?209:255),
                alphaColor(bottom,transparent?192:255)});
        d.setCornerRadius(dp(radius));
        int stroke=mixColor(line,SOFT,.28f);
        d.setStroke(Math.max(1,dp(1)),alphaColor(stroke,210));
        return d;
    }
    private GradientDrawable glassChip(int color,float radius){
        return glassEffect?glassPanel(color,radius,LINE):solidBackground(color,radius);
    }
    private GradientDrawable glassHero(int[] colors,float radius,int line){
        int[] tones=colors.clone();
        if(glassEffect){
            tones[0]=safeSurface(mixColor(tones[0],Color.WHITE,.08f),BG,TEXT);
            boolean transparent=allowGlassTransparency();
            for(int i=0;i<tones.length;i++)tones[i]=alphaColor(tones[i],transparent?233-i*18:255);
        }
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TL_BR,tones);
        d.setCornerRadius(dp(radius));
        d.setStroke(Math.max(1,dp(1)),glassEffect?mixColor(line,SOFT,.35f):line);
        return d;
    }
    private GradientDrawable glossyControl(int color,int foreground,float radius){
        if(!glassEffect)return solidBackground(color,radius);
        int top=mixColor(color,Color.WHITE,.11f);
        int bottom=mixColor(color,Color.BLACK,.085f);
        double minimum=Math.min(4.5,contrast(color,foreground));
        if(contrast(top,foreground)<minimum)top=color;
        if(contrast(bottom,foreground)<minimum)bottom=color;
        GradientDrawable d=new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{top,color,bottom});
        d.setCornerRadius(dp(radius));
        d.setStroke(Math.max(1,dp(1)),alphaColor(mixColor(color,Color.WHITE,.23f),180));
        return d;
    }
    private final class AmbientBackdrop extends android.graphics.drawable.Drawable{
        private final int base,accent,highlight;
        private final Paint backgroundPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.DITHER_FLAG);
        private Shader baseShader,glowTop,glowBottom;
        AmbientBackdrop(int base,int accent,int highlight){this.base=base;this.accent=accent;this.highlight=highlight;}
        @Override protected void onBoundsChange(Rect bounds){
            float width=bounds.width(),height=bounds.height();
            if(width<=0||height<=0)return;
            float x=bounds.left,y=bounds.top;
            boolean dark=readableOn(base)==Color.WHITE;
            // Prevent the ambient tint from making the main text unreadable.
            int top=safeSurface(mixColor(base,accent,dark?.16f:.13f),base,TEXT);
            int low=safeSurface(mixColor(base,highlight,dark?.065f:.05f),base,TEXT);
            baseShader=new LinearGradient(x,y,x+width*.82f,y+height,new int[]{top,base,low},new float[]{0f,.54f,1f},Shader.TileMode.CLAMP);
            float radius=Math.max(width,height*.46f);
            int tintTop=safeSurface(mixColor(base,accent,.28f),base,TEXT);
            int tintBottom=safeSurface(mixColor(base,highlight,.18f),base,TEXT);
            glowTop=new RadialGradient(x+width*.12f,y+height*.10f,radius,
                    new int[]{alphaColor(tintTop,180),alphaColor(tintTop,0)},null,Shader.TileMode.CLAMP);
            glowBottom=new RadialGradient(x+width*.92f,y+height*.78f,radius*.85f,
                    new int[]{alphaColor(tintBottom,135),alphaColor(tintBottom,0)},null,Shader.TileMode.CLAMP);
        }
        @Override public void draw(Canvas canvas){
            Rect b=getBounds();backgroundPaint.setColor(base);backgroundPaint.setShader(baseShader);canvas.drawRect(b,backgroundPaint);
            if(glowTop!=null){glowPaint.setShader(glowTop);canvas.drawRect(b,glowPaint);}
            if(glowBottom!=null){glowPaint.setShader(glowBottom);canvas.drawRect(b,glowPaint);}
        }
        @Override public void setAlpha(int alpha){backgroundPaint.setAlpha(alpha);glowPaint.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(ColorFilter filter){backgroundPaint.setColorFilter(filter);glowPaint.setColorFilter(filter);invalidateSelf();}
        @Override public int getOpacity(){return PixelFormat.OPAQUE;}
    }
    private void space(LinearLayout l,int h){l.addView(new View(this),lp(-1,h));}
    private void gap(LinearLayout l,int w){l.addView(new View(this),lp(w,1));}
    private void addLine(LinearLayout l){View v=new View(this);v.setBackgroundColor(LINE);l.addView(v,lp(-1,1));}
    private void label(LinearLayout l,String title,String subtitle){l.addView(heading(title,21));if(subtitle!=null&&!subtitle.isEmpty()){space(l,4);l.addView(text(subtitle,13,MUTED,false));}}
    private void click(View v,Runnable r,String accessibility){v.setClickable(true);v.setFocusable(true);if(accessibility!=null)v.setContentDescription(accessibility);v.setOnClickListener(x->r.run());}
    private LinearLayout iconButton(String icon,int color,int size,String accessibility,Runnable action,boolean fill){LinearLayout b=row();b.setGravity(Gravity.CENTER);if(fill)b.setBackground(bg(CARD,12));Glyph g=new Glyph(icon,color);b.addView(g,lp(22,22));click(b,action,accessibility);return b;}
    private LinearLayout button(String label,String symbol,boolean primary,Runnable action){LinearLayout b=row();b.setGravity(Gravity.CENTER);b.setPadding(dp(13),dp(11),dp(13),dp(11));b.setBackground(primary?glossyControl(LAV,ON_ACCENT,12):bordered(CARD,12,LINE));int fg=primary?ON_ACCENT:TEXT;if(symbol!=null){b.addView(new Glyph(symbol,fg),lp(18,18));gap(b,8);}TextView t=text(label,14,fg,true);b.addView(t);click(b,action,label);return b;}
    private void message(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
    private Track current(){return player==null?null:player.current();}
    private boolean playing(){return player!=null&&player.isPlaying();}
    private void beginPlayback(){try{startService(new Intent(this,PlaybackService.class));}catch(Exception e){message("Playback service could not start.");}}
    private void playToggle() {
        if (player == null || current() == null) {
            message("Manage your library in Settings.");
            return;
        }

        if (playing()) {
            player.pause();
        } else {
            beginPlayback();
            player.play();
        }
    }
    private void select(Track t){if(player==null)return;beginPlayback();player.selectAll(t.uri);}
    private void selectCollection(Track t,List<Track> collection,String title,boolean toggle){
        if(player==null)return;beginPlayback();player.selectCollection(t.uri,collection,title,toggle);
    }
    private String validTab(String next){
        if("Library".equals(next)||"Favorites".equals(next)||"Settings".equals(next))return next;
        return "Home";
    }
    private void setTab(String next){
        tab=validTab(next);query="";librarySection="Overview";libraryGroup=null;
        scroll.scrollTo(0,0);refresh();
    }
    private void openLibrarySection(String section){tab="Library";librarySection=section;libraryGroup=null;query="";scroll.scrollTo(0,0);refresh();}
    private void openLibraryGroup(String group){libraryGroup=group;query="";scroll.scrollTo(0,0);refresh();}
    private void libraryBack(){
        if(libraryGroup!=null){libraryGroup=null;query="";scroll.scrollTo(0,0);refresh();}
        else openLibrarySection("Overview");
    }
    @Override public void onBackPressed(){
        if("Library".equals(tab)&&(!"Overview".equals(librarySection)||libraryGroup!=null)){libraryBack();return;}
        if(!"Home".equals(tab)){setTab("Home");return;}
        super.onBackPressed();
    }
    private void refresh(){
        int y=scroll==null?0:scroll.getScrollY();
        boolean full="Home".equals(tab);
        LinearLayout target=full?playerBody:browseBody;
        if(body!=target)body.removeAllViews();
        body=target;body.removeAllViews();
        scroll.setVisibility(full?View.GONE:View.VISIBLE);
        playerBody.setVisibility(full?View.VISIBLE:View.GONE);
        boolean shortScreen=full&&isLandscapePlayer();
        header.setPadding(dp(18),dp(shortScreen?4:10),dp(18),dp(shortScreen?4:10));
        header.getLayoutParams().height=dp(shortScreen?48:60);
        header.requestLayout();
        nav.getLayoutParams().height=dp(isLandscapePlayer()?52:66);
        nav.setPadding(dp(5),dp(isLandscapePlayer()?2:5),dp(5),dp(isLandscapePlayer()?2:4));
        nav.requestLayout();
        applyThemeChrome();refreshHeader();seek=null;nowTime=null;nowDuration=null;applyScreenPreference();
        switch(tab){case "Library":renderLibrary(false);break;case "Favorites":renderLibrary(true);break;case "Settings":renderSettings();break;default:renderNow();}
        refreshMini();refreshNav();updateProgress();
        if(!full)scroll.post(()->scroll.scrollTo(0,y));
    }
    private void refreshHeader(){
        header.removeAllViews();
        LinearLayout brand=row();
        LinearLayout mark=row();mark.setGravity(Gravity.CENTER);
        ImageView logo=new ImageView(this);
        logo.setImageResource(R.drawable.lavender_logo_transparent);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);logo.setBackgroundColor(Color.TRANSPARENT);
        if(customPalette)logo.setColorFilter(SOFT);
        int logoSize=isLandscapePlayer()?32:39;
        mark.addView(logo,lp(logoSize,logoSize));brand.addView(mark,lp(logoSize,logoSize));gap(brand,10);
        LinearLayout words=column();words.setGravity(Gravity.CENTER_VERTICAL);
        boolean compactTitle=hasBackgroundImportNotice()&&getResources().getDisplayMetrics().widthPixels<dp(370);
        TextView title=heading("Settings".equals(tab)?"Settings":"Lavender Music",isLandscapePlayer()||compactTitle?18:22);
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);words.addView(title,lp(-1,-2));
        brand.addView(words,weight(1,-1));header.addView(brand,new LinearLayout.LayoutParams(0,-1,1));
        appendImportIndicator();
        Track t=current();
        if("Home".equals(tab)&&t!=null)header.addView(iconButton("more",SOFT,40,"Track options",()->showTrackActions(t,null),false),lp(42,42));
    }
    private void refreshNav() {
        nav.setVisibility(View.VISIBLE);
        boolean shortNav=isLandscapePlayer();
        nav.removeAllViews();

        String[] names={"Home","Library","Favorites","Settings"};
        String[] icons={"home","music","heart","settings"};

        for (int i = 0; i < names.length; i++) {
            String name = names[i];

            boolean selected=tab.equals(name);

            LinearLayout item = column();
            item.setGravity(Gravity.CENTER);
            item.setPadding(0,dp(shortNav?2:5),0,dp(shortNav?1:3));

            LinearLayout holder = row();
            holder.setGravity(Gravity.CENTER);

            if (selected) {
                holder.setBackground(glassChip(themeSurface(0xff484553,.19f), 10));
            }

            holder.addView(
                    new Glyph(icons[i], selected ? SOFT : MUTED),
                    lp(22, 22)
            );

            item.addView(holder,lp(46,shortNav?26:31));
            space(item,shortNav?2:4);

            TextView navLabel = text(
                    name, 10, selected ? TEXT : MUTED, selected
            );

            navLabel.setGravity(Gravity.CENTER);
            item.addView(navLabel, lp(-1, -2));

            nav.addView(item, weight(1, -1));
            click(item, () -> setTab(name), name);
        }
    }
    private void refreshMini(){
        mini.removeAllViews();
        mini.setVisibility(View.GONE);
        miniSeek=null;
    }
    // ---------- Lavender Music: redesigned Home ----------
    private Art homeArt(Track track){
        if(track==null)return new Art(null,null);
        Track selected=current();
        if(selected!=null&&selected.uri.equals(track.uri)){
            return new Art(track,player.art());
        }

        final String uri=track.uri;
        Bitmap cached=homeArtCache.get(uri);
        Art art=new Art(track,cached);
        if(cached!=null||missingHomeArt.contains(uri))return art;
        ArrayList<Art> waiting=waitingHomeArt.get(uri);
        if(waiting!=null){
            waiting.add(art);
            return art;
        }
        waiting=new ArrayList<>();
        waiting.add(art);
        waitingHomeArt.put(uri,waiting);
        try{
            io.execute(()->{
                Bitmap bitmap=null;
                MediaMetadataRetriever retriever=new MediaMetadataRetriever();
                try{
                    retriever.setDataSource(this,Uri.parse(uri));
                    byte[] bytes=retriever.getEmbeddedPicture();
                    if(bytes!=null&&bytes.length>0){
                        BitmapFactory.Options options=new BitmapFactory.Options();
                        options.inJustDecodeBounds=true;
                        BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                        int sample=1;
                        while(options.outWidth/sample>320||options.outHeight/sample>320)sample*=2;
                        options.inJustDecodeBounds=false;
                        options.inSampleSize=sample;
                        bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
                    }
                }catch(Exception ignored){}
                finally{try{retriever.release();}catch(Exception ignored){}}
                final Bitmap image=bitmap;
                runOnUiThread(()->{
                    ArrayList<Art> views=waitingHomeArt.remove(uri);
                    if(isFinishing()||isDestroyed())return;
                    if(image==null)missingHomeArt.add(uri);
                    else homeArtCache.put(uri,image);
                    if(views!=null&&image!=null)
                        for(Art view:views)view.setImage(image);
                });
            });
        }catch(RejectedExecutionException ignored){waitingHomeArt.remove(uri);}
        return art;
    }

    private int count(){return player==null?0:player.tracks.size();}
    private void empty(LinearLayout target,String title,String copy,boolean action){LinearLayout c=column();c.setGravity(Gravity.CENTER);c.setPadding(dp(20),dp(25),dp(20),dp(25));c.setBackground(bordered(PANEL,14,LINE));c.addView(new Glyph("music",LAV),lp(34,34));space(c,12);TextView h=heading(title,16);h.setGravity(Gravity.CENTER);c.addView(h);space(c,7);TextView p=text(copy,13,MUTED,false);p.setGravity(Gravity.CENTER);c.addView(p,lp(-1,-2));target.addView(c,lp(-1,-2));}
    // The library overview opens a focused category rather than crowding every list.
    private static final String[] LIBRARY_SECTIONS = {
            "Tracks", "Playlists", "Albums",
            "Artists", "Album artists", "Composers",
            "Genres", "Recent"
    };

    private static final String[] LIBRARY_ICONS = {
            "music", "queue", "disc",
            "person", "people", "wave",
            "tag", "timer"
    };
    private static String tagName(String value,String fallback){return value==null||value.trim().isEmpty()?fallback:value.trim();}
    private static final class LibraryGroup {
        final String id,title,description;
        final ArrayList<Track> tracks=new ArrayList<>();
        final HashSet<String> seen=new HashSet<>();
        LibraryGroup(String id,String title,String description){this.id=id;this.title=title;this.description=description;}
    }
    private String albumKey(Track t){
        return tagName(t.album,"Unknown album")+"\u001f"+tagName(t.albumArtist,tagName(t.artist,"Unknown artist"));
    }
    private void addGroup(Map<String,LibraryGroup> groups,String key,String title,String description,Track t){
        LibraryGroup g=groups.get(key);
        if(g==null){g=new LibraryGroup(key,title,description);groups.put(key,g);}
        if(g.seen.add(t.uri))g.tracks.add(t);
    }
    private ArrayList<LibraryGroup> groupsFor(String section){
        TreeMap<String,LibraryGroup> groups=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if(player==null)return new ArrayList<>();
        if("Playlists".equals(section)){
            for(String name:player.playlistNames()){
                LibraryGroup g=new LibraryGroup(name,name,"");
                g.tracks.addAll(player.playlistTracks(name));groups.put(name,g);
            }
        }else for(Track t:player.tracks){
            if("Albums".equals(section)){
                addGroup(groups,albumKey(t),tagName(t.album,"Unknown album"),tagName(t.albumArtist,tagName(t.artist,"Unknown artist")),t);
            }else if("Artists".equals(section)){
                String name=tagName(t.artist,"Unknown artist");addGroup(groups,name,name,"",t);
            }else if("Album artists".equals(section)){
                String name=tagName(t.albumArtist,"Unknown album artist");addGroup(groups,name,name,"",t);
            }else if("Composers".equals(section)||"Genres".equals(section)){
                String value="Composers".equals(section)?tagName(t.composer,"Unknown composer"):tagName(t.genre,"Unknown genre");
                for(String piece:value.split(";")){
                    String name=piece.trim();if(!name.isEmpty())addGroup(groups,name,name,"",t);
                }
            }
        }
        if("Albums".equals(section))for(LibraryGroup g:groups.values())g.tracks.sort((x,y)->{
            int d=Integer.compare(x.discNumber>0?x.discNumber:1,y.discNumber>0?y.discNumber:1);
            if(d!=0)return d;
            d=Integer.compare(x.trackNumber>0?x.trackNumber:Integer.MAX_VALUE,y.trackNumber>0?y.trackNumber:Integer.MAX_VALUE);
            return d!=0?d:x.title.compareToIgnoreCase(y.title);
        });
        return new ArrayList<>(groups.values());
    }
    private String sectionIcon(String section){
        for(int i=0;i<LIBRARY_SECTIONS.length;i++)if(LIBRARY_SECTIONS[i].equals(section))return LIBRARY_ICONS[i];
        return "music";
    }
    private boolean isGrouped(String section){return !("Tracks".equals(section)||"Favorites".equals(section)||"Recent".equals(section));}
    private int sectionCount(String section){
        if(player==null)return 0;
        if("Tracks".equals(section))return count();
        if("Favorites".equals(section)){int n=0;for(Track t:player.tracks)if(t.favorite)n++;return n;}
        if("Recent".equals(section))return player.recentlyPlayed().size();
        return groupsFor(section).size();
    }
    private void renderLibraryOverview(){
        label(body,"Music library",count()+" tracks in your collection");space(body,17);
        if(player!=null&&player.scanningLibraryTags()){
            body.addView(text(player.tagScanStatus(),12,SOFT,false),lp(-1,-2));space(body,10);
        }
        for(int i=0;i<LIBRARY_SECTIONS.length;i+=3){
            LinearLayout line=row();
            for(int j=i;j<Math.min(i+3,LIBRARY_SECTIONS.length);j++){
                final String section=LIBRARY_SECTIONS[j];
                LinearLayout tile=column();tile.setGravity(Gravity.CENTER);
                tile.setPadding(dp(5),dp(9),dp(5),dp(8));tile.setBackground(bordered(PANEL,14,LINE));
                LinearLayout icon=row();icon.setGravity(Gravity.CENTER);icon.setBackground(glassChip(themeSurface(0xff494451,.17f),10));
                icon.addView(new Glyph(LIBRARY_ICONS[j],SOFT),lp(23,23));tile.addView(icon,lp(40,40));
                space(tile,7);
                TextView title=text(section,12,TEXT,true);title.setGravity(Gravity.CENTER);title.setMaxLines(2);
                tile.addView(title,lp(-1,-2));space(tile,4);
                TextView count=text(String.valueOf(sectionCount(section)),11,MUTED,false);count.setGravity(Gravity.CENTER);
                tile.addView(count,lp(-1,-2));
                click(tile,()->openLibrarySection(section),"Browse "+section);
                line.addView(tile,weight(1,105));if(j < Math.min(i+3, LIBRARY_SECTIONS.length)-1)
                    gap(line,8);
            }
            body.addView(line,lp(-1,-2));space(body,8);
        }
    }
    private LibraryGroup findGroup(String section,String key){
        if(key==null)return null;
        for(LibraryGroup g:groupsFor(section))if(g.id.equalsIgnoreCase(key))return g;
        return null;
    }
    private boolean matchesTrack(Track t,String q){
        if(q.isEmpty())return true;
        return (t.title+" "+t.artist+" "+t.album+" "+t.albumArtist+" "+t.composer+" "+t.genre).toLowerCase(Locale.ROOT).contains(q);
    }
    private ArrayList<Track> sectionTracks(String section){
        ArrayList<Track> list=new ArrayList<>();
        if(player==null)return list;
        if("Recent".equals(section))return recentAdded?player.recentlyAdded():player.recentlyPlayed();
        for(Track t:player.tracks)if(!"Favorites".equals(section)||t.favorite)list.add(t);
        if("Tracks".equals(section)||"Favorites".equals(section))list.sort((a,b)->a.title.compareToIgnoreCase(b.title));
        return list;
    }
    private void renderLibrary(boolean onlyFavorites){
        String section=onlyFavorites?"Favorites":librarySection;
        if("Overview".equals(section)){renderLibraryOverview();return;}
        LibraryGroup group=onlyFavorites?null:findGroup(section,libraryGroup);
        if(libraryGroup!=null&&group==null&&!onlyFavorites)libraryGroup=null;
        if(!onlyFavorites){
            LinearLayout back=row();back.addView(new Glyph("back",SOFT),lp(20,20));gap(back,8);
            back.addView(text(group!=null?section:"Library",13,SOFT,true));back.setPadding(0,dp(7),0,dp(7));
            click(back,this::libraryBack,"Back to library");body.addView(back,lp(-1,38));
        }
        label(body,group!=null?group.title:section,group!=null?group.tracks.size()+" tracks"+(group.description.isEmpty()?"":" · "+group.description):null);
        space(body,12);
        if("Recent".equals(section)){
            LinearLayout modes=row();
            modes.addView(button("Played",null,!recentAdded,()->{recentAdded=false;query="";refresh();}),weight(1,-2));gap(modes,8);
            modes.addView(button("Added",null,recentAdded,()->{recentAdded=true;query="";refresh();}),weight(1,-2));
            body.addView(modes);space(body,12);
        }
        if("Playlists".equals(section)&&group==null){
            body.addView(button("New playlist","plus",true,()->createPlaylistDialog(null)),lp(-1,-2));space(body,12);
        }
        if(group!=null){
            final LibraryGroup selected=group;
            LinearLayout actions=row();
            if(!selected.tracks.isEmpty()){
                actions.addView(button("Play all","play",true,()->selectCollection(selected.tracks.get(0),selected.tracks,collectionTitle(section,selected.title),false)),weight(1,45));
                if("Playlists".equals(section))gap(actions,8);
            }
            if("Playlists".equals(section))actions.addView(button("Manage","queue",false,()->playlistMenu(selected.title)),weight(1,45));
            if(actions.getChildCount()>0){body.addView(actions,lp(-1,-2));space(body,12);}
            if("Playlists".equals(section)){body.addView(button("Add tracks","plus",false,()->addTracksDialog(selected.title)),lp(-1,-2));space(body,12);}
        }
        if(player!=null&&player.scanningLibraryTags()&&isGrouped(section)&&!"Playlists".equals(section)){
            body.addView(text(player.tagScanStatus(),12,SOFT,false),lp(-1,-2));space(body,8);
        }
        LinearLayout searchBar=row();searchBar.setPadding(dp(12),0,dp(12),0);searchBar.setBackground(bordered(PANEL,11,LINE));
        searchBar.addView(new Glyph("search",MUTED),lp(19,19));gap(searchBar,8);
        EditText field=new EditText(this);field.setTextColor(TEXT);field.setHintTextColor(MUTED);field.setTextSize(14);
        field.setHint("Search "+section.toLowerCase(Locale.ROOT));field.setText(query);field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);field.setBackgroundColor(Color.TRANSPARENT);
        searchBar.addView(field,weight(1,48));body.addView(searchBar);space(body,14);
        LinearLayout list=column();body.addView(list,lp(-1,-2));populateLibrary(list,section);
        field.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){query=s.toString();populateLibrary(list,section);}
            public void afterTextChanged(Editable e){}
        });
        body.setFocusableInTouchMode(true);body.requestFocus();
    }
    private String collectionTitle(String section,String name){
        return "Playlists".equals(section)?"Playlist: "+name:name;
    }
    private void populateLibrary(LinearLayout target,String section){
        target.removeAllViews();
        String q=query.trim().toLowerCase(Locale.ROOT);
        LibraryGroup selected="Favorites".equals(tab)?null:findGroup(section,libraryGroup);
        if(isGrouped(section)&&selected==null){
            ArrayList<LibraryGroup> groups=groupsFor(section);
            int displayed=0;
            for(LibraryGroup g:groups){
                boolean matched=q.isEmpty()||(g.title+" "+g.description).toLowerCase(Locale.ROOT).contains(q);
                if(!matched)for(Track t:g.tracks)if(matchesTrack(t,q)){matched=true;break;}
                if(!matched)continue;
                LinearLayout r=row();r.setPadding(dp(11),dp(10),dp(11),dp(10));r.setBackground(bordered(PANEL,13,LINE));
                if("Albums".equals(section)&&!g.tracks.isEmpty())r.addView(homeArt(g.tracks.get(0)),lp(49,49));
                else r.addView(settingIcon(sectionIcon(section)),lp(46,46));
                gap(r,11);
                LinearLayout words=column();TextView title=text(g.title,15,TEXT,true);title.setMaxLines(2);
                words.addView(title,lp(-1,-2));space(words,4);
                String details=g.tracks.size()+" tracks"+(g.description.isEmpty()?"":" · "+g.description);
                words.addView(text(details,12,MUTED,false),lp(-1,-2));
                r.addView(words,weight(1,-2));r.addView(new Glyph("chevron",SOFT),lp(20,20));
                click(r,()->openLibraryGroup(g.id),"Open "+g.title);
                if("Playlists".equals(section))r.setOnLongClickListener(v->{playlistMenu(g.title);return true;});
                target.addView(r,lp(-1,-2));space(target,8);displayed++;
            }
            if(displayed==0)empty(target,"No "+section.toLowerCase(Locale.ROOT),q.isEmpty()?"Playlists".equals(section)?"Create a playlist to organize your songs.":"No matching music tags yet.":"Try a different search.",false);
            return;
        }
        ArrayList<Track> all=selected!=null?selected.tracks:sectionTracks(section);
        ArrayList<Track> filtered=new ArrayList<>();
        for(Track t:all)if(matchesTrack(t,q))filtered.add(t);
        if(filtered.isEmpty()){
            empty(target,q.isEmpty()?"No tracks yet":"No matching tracks",q.isEmpty()?"Favorites".equals(section)?"Tap a heart to save a track.":"Recent".equals(section)&&!recentAdded?"Your listening history appears here.":"Your collection is empty.":"Try a different search.",false);
            return;
        }
        LinearLayout box=column();box.setPadding(dp(7),dp(3),dp(7),dp(3));box.setBackground(bordered(PANEL,14,LINE));
        String queueTitle=selected==null?section:collectionTitle(section,selected.title);
        String playlist="Playlists".equals(section)&&selected!=null?selected.title:null;
        for(int i=0;i<filtered.size();i++){
            Track t=filtered.get(i);
            trackRow(box,t,i,()->selectCollection(t,filtered,queueTitle,true),playlist);
            if(i<filtered.size()-1)addLine(box);
        }
        target.addView(box,lp(-1,-2));
    }

    // Playlist creation, editing and membership are stored by the service.
    private void createPlaylistDialog(Track first){
        if(player==null)return;
        EditText input=new EditText(this);input.setHint("Playlist name");input.setSingleLine(true);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});
        LinearLayout wrapper=column();wrapper.setPadding(dp(22),dp(6),dp(22),0);wrapper.addView(input,lp(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("New playlist").setView(wrapper)
                .setNegativeButton("Cancel",null).setPositiveButton("Create",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(player==null)return;
            String name=input.getText().toString().trim();
            if(!player.createPlaylist(name)){input.setError("Enter a unique playlist name");return;}
            if(first!=null){player.addToPlaylist(name,Collections.singletonList(first));message("Added to "+name);}
            else{librarySection="Playlists";libraryGroup=name;tab="Library";query="";refresh();}
            dialog.dismiss();
        }));dialog.show();
    }
    private void choosePlaylist(Track track){
        if(player==null)return;
        ArrayList<String> choices=player.playlistNames();choices.add("＋ New playlist");
        new AlertDialog.Builder(this).setTitle("Add to playlist").setItems(choices.toArray(new String[0]),(d,i)->{
            if(player==null)return;
            if(i==choices.size()-1)createPlaylistDialog(track);
            else{player.addToPlaylist(choices.get(i),Collections.singletonList(track));message("Added to "+choices.get(i));}
        }).setNegativeButton("Cancel",null).show();
    }
    private void addTracksDialog(String name){
        if(player==null)return;
        ArrayList<Track> tracks=new ArrayList<>(player.tracks);
        HashSet<String> already=new HashSet<>();for(Track t:player.playlistTracks(name))already.add(t.uri);
        tracks.removeIf(t->already.contains(t.uri));tracks.sort((a,b)->a.title.compareToIgnoreCase(b.title));
        if(tracks.isEmpty()){message("No more tracks to add.");return;}
        String[] labels=new String[tracks.size()];boolean[] checked=new boolean[tracks.size()];
        for(int i=0;i<tracks.size();i++)labels[i]=tracks.get(i).title+" · "+tracks.get(i).artist;
        new AlertDialog.Builder(this).setTitle("Add tracks to "+name).setMultiChoiceItems(labels,checked,(d,i,on)->checked[i]=on)
                .setNegativeButton("Cancel",null).setPositiveButton("Add selected",(d,w)->{
                    if(player==null)return;ArrayList<Track> selected=new ArrayList<>();
                    for(int i=0;i<checked.length;i++)if(checked[i])selected.add(tracks.get(i));
                    player.addToPlaylist(name,selected);message(selected.size()+" tracks added.");
                }).show();
    }
    private void playlistMenu(String name){
        if(player==null)return;
        new AlertDialog.Builder(this).setTitle(name).setItems(new String[]{"Add tracks","Rename playlist","Delete playlist"},(d,i)->{
            if(i==0)addTracksDialog(name);
            else if(i==1)renamePlaylistDialog(name);
            else new AlertDialog.Builder(this).setTitle("Delete playlist?").setMessage("Songs will remain in your music library.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Delete",(x,y)->{
                            if(player==null)return;if(name.equals(libraryGroup))libraryGroup=null;player.deletePlaylist(name);
                        }).show();
        }).setNegativeButton("Cancel",null).show();
    }
    private void renamePlaylistDialog(String old){
        if(player==null)return;
        EditText edit=new EditText(this);edit.setSingleLine(true);edit.setText(old);
        edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(60)});edit.setSelectAllOnFocus(true);
        LinearLayout wrapper=column();wrapper.setPadding(dp(22),dp(6),dp(22),0);wrapper.addView(edit,lp(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Rename playlist").setView(wrapper)
                .setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(player==null)return;String name=edit.getText().toString().trim();
            boolean opened=old.equals(libraryGroup);if(opened)libraryGroup=name;
            if(!player.renamePlaylist(old,name)){if(opened)libraryGroup=old;edit.setError("Enter a unique name");return;}
            dialog.dismiss();
        }));dialog.show();
    }
    private void showTrackActions(Track track,String playlist){
        ArrayList<String> choices=new ArrayList<>();choices.add("Add to playlist");
        if(playlist!=null)choices.add("Remove from playlist");
        choices.add("Remove from music library");
        new AlertDialog.Builder(this).setTitle(track.title).setItems(choices.toArray(new String[0]),(d,i)->{
            if(player==null)return;
            if(i==0)choosePlaylist(track);
            else if(playlist!=null&&i==1)player.removeFromPlaylist(playlist,track.uri);
            else new AlertDialog.Builder(this).setTitle("Remove track?").setMessage("Remove "+track.title+" from Lavender Music? The original file will not be deleted.")
                        .setNegativeButton("Cancel",null).setPositiveButton("Remove",(x,y)->{if(player!=null)player.remove(track.uri);}).show();
        }).setNegativeButton("Cancel",null).show();
    }
    private void trackRow(LinearLayout parent,Track t,int n){
        trackRow(parent,t,n,()->{if(player!=null){beginPlayback();player.select(t.uri,true);}},null);
    }
    private void trackRow(LinearLayout parent,Track t,int n,Runnable selection,String playlist){
        boolean active=current()!=null&&current().uri.equals(t.uri);LinearLayout r=row();r.setPadding(dp(5),dp(9),dp(5),dp(9));if(active)r.setBackground(glassChip(themeSurface(0xff423f4b,.17f),10));TextView num=text(active&&playing()?"♪":String.format(Locale.US,"%02d",n+1),11,active?SOFT:MUTED,true);num.setGravity(Gravity.CENTER);r.addView(num,lp(23,-2));gap(r,5);
        r.addView(new Art(t,active&&player!=null?player.art():null),lp(45,45));gap(r,10);LinearLayout labels=column();TextView name=text(t.title,14,TEXT,true);name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);labels.addView(name);space(labels,4);TextView artist=text(t.artist+"  ·  "+t.format,11,MUTED,false);artist.setSingleLine(true);artist.setEllipsize(TextUtils.TruncateAt.END);labels.addView(artist);r.addView(labels,weight(1,-2));
        TextView duration=text(formatTime((int)t.duration),11,MUTED,false);r.addView(duration,lp(-2,-2));gap(r,3);r.addView(iconButton(t.favorite?"heartFill":"heart",t.favorite?SOFT:MUTED,38,"Toggle favorite for "+t.title,()->player.favorite(t.uri),false),lp(36,42));click(r,selection,t.title+", "+t.artist);r.setOnLongClickListener(v->{showTrackActions(t,playlist);return true;});parent.addView(r,lp(-1,-2));
    }
    // The fixed player uses a dedicated non-scrollable container. Artwork
    // consumes only the free measured space after all controls are laid out.
    private boolean isLandscapePlayer(){
        return getResources().getConfiguration().screenWidthDp>=500&&
                getResources().getConfiguration().screenWidthDp>getResources().getConfiguration().screenHeightDp;
    }
    private int calculatePlayerMode(){
        int h=playerBody!=null&&playerBody.getHeight()>0?
                Math.round(playerBody.getHeight()/getResources().getDisplayMetrics().density):
                getResources().getConfiguration().screenHeightDp-126;
        if(isLandscapePlayer())return h<290||getResources().getConfiguration().fontScale>1.2f?3:2;
        return h<530||getResources().getConfiguration().fontScale>1.25f?1:0;
    }
    private final class PlayerArtworkSlot extends FrameLayout{
        private final FrameLayout frame;
        PlayerArtworkSlot(Track track,Bitmap bitmap){
            super(MainActivity.this);
            setClipChildren(false);setClipToPadding(false);
            frame=new FrameLayout(MainActivity.this);
            frame.setPadding(dp(5),dp(5),dp(5),dp(5));
            frame.setBackground(glassHero(new int[]{
                            themeSurface(0xff494554,.20f),themeSurface(0xff37343e,.09f),themeSurface(0xff2d2b31,.02f)},
                    21,themeBorder(0xff514c5e)));
            if(glassEffect)frame.setElevation(dp(3));
            frame.addView(new Art(track,bitmap),new FrameLayout.LayoutParams(-1,-1));
            FrameLayout.LayoutParams square=new FrameLayout.LayoutParams(0,0,Gravity.CENTER);
            addView(frame,square);
        }
        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int w=MeasureSpec.getSize(widthSpec),h=MeasureSpec.getSize(heightSpec);
            int side=Math.max(0,Math.min(dp(345),Math.min(w-dp(10),h-dp(6))));
            FrameLayout.LayoutParams size=(FrameLayout.LayoutParams)frame.getLayoutParams();
            size.width=side;size.height=side;
            super.onMeasure(widthSpec,heightSpec);
        }
    }

    private void renderNow(){
        Track t=current();playerLayoutMode=calculatePlayerMode();
        if(t==null){
            empty(body,"Your music awaits","Choose a track in Library or manage music in Settings.",false);
            return;
        }
        final boolean landscape=playerLayoutMode>=2;
        final boolean compact=playerLayoutMode!=0;
        final boolean tiny=playerLayoutMode==3;
        LinearLayout details=column();
        PlayerArtworkSlot artwork=new PlayerArtworkSlot(t,player.art());

        if(landscape){
            LinearLayout wide=row();wide.setGravity(Gravity.CENTER_VERTICAL);wide.setBaselineAligned(false);
            wide.addView(artwork,new LinearLayout.LayoutParams(0,-1,.92f));
            gap(wide,12);details.setGravity(Gravity.CENTER_VERTICAL);
            wide.addView(details,new LinearLayout.LayoutParams(0,-1,1.08f));
            body.addView(wide,new LinearLayout.LayoutParams(-1,-1));
        }else{
            body.addView(artwork,new LinearLayout.LayoutParams(-1,0,1));
            body.addView(details,lp(-1,-2));
        }

        // Compact track identity (never let long names displace playback controls).
        LinearLayout identity=row();
        LinearLayout words=column();
        TextView title=heading(t.title,compact?19:22);
        title.setMaxLines(compact?1:2);title.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(title,lp(-1,-2));space(words,compact?3:4);
        String artistLine=compact?t.artist+" · "+t.album:t.artist;
        TextView artist=text(artistLine,compact?12:14,SOFT,false);
        artist.setSingleLine(true);artist.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(artist,lp(-1,-2));
        if(!compact){
            space(words,3);TextView album=text(t.album,11,MUTED,false);
            album.setSingleLine(true);album.setEllipsize(TextUtils.TruncateAt.END);words.addView(album,lp(-1,-2));
        }
        identity.addView(words,weight(1,-2));gap(identity,8);
        LinearLayout favorite=iconButton(t.favorite?"heartFill":"heart",t.favorite?SOFT:MUTED,42,
                t.favorite?"Remove from favorites":"Add to favorites",()->{if(player!=null)player.favorite(t.uri);},true);
        favorite.setBackground(glassChip(themeSurface(0xff45414f,.15f),14));
        identity.addView(favorite,lp(42,42));
        details.addView(identity,lp(-1,-2));space(details,compact?5:7);

        // One-line source information remains visible; tap for complete metadata.
        LinearLayout quality=row();quality.setPadding(dp(8),dp(compact?5:7),dp(8),dp(compact?5:7));
        quality.setBackground(bordered(PANEL,12,LINE));quality.addView(new Glyph("disc",SOFT),lp(17,17));gap(quality,7);
        String format=t.format==null||t.format.trim().isEmpty()?"Audio":t.format.toUpperCase(Locale.ROOT);
        TextView resolution=text(format+" · "+player.sourceResolution(),compact?10:12,TEXT,true);
        resolution.setSingleLine(true);resolution.setEllipsize(TextUtils.TruncateAt.END);
        quality.addView(resolution,weight(1,-2));gap(quality,4);
        if("PCM active".equals(player.driverFlag())){
            TextView hi=text("PCM",10,SOFT,true);hi.setPadding(dp(5),dp(3),dp(5),dp(3));
            hi.setBackground(glassChip(themeSurface(0xff575163,.22f),7));quality.addView(hi,lp(-2,-2));
        }
        quality.addView(new Glyph("chevron",MUTED),lp(16,16));
        click(quality,this::showAudioDetails,"Source audio information");
        details.addView(quality,lp(-1,-2));space(details,compact?5:7);

        LinearLayout transport=column();transport.setBackground(bordered(PANEL,17,LINE));
        transport.setPadding(dp(8),dp(5),dp(8),dp(compact?4:7));
        seek=new SeekBar(this);seek.setMax(1000);seek.setEnabled(player.ready);
        seek.setPadding(dp(1),0,dp(1),0);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(SOFT));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(SOFT));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(LINE));
        wireSeek(seek);seek.setContentDescription("Seek audio");
        transport.addView(seek,lp(-1,compact?25:29));
        LinearLayout times=row();
        nowTime=text(formatTime(player.position()),11,TEXT,true);
        times.addView(nowTime,weight(1,-2));
        TextView state=text(player.preparing?"Loading":playing()?"Playing":player.ready?"Paused":"Ready",10,SOFT,true);
        state.setGravity(Gravity.CENTER);times.addView(state,weight(1,-2));
        nowDuration=text(formatTime(player.duration()),11,MUTED,true);
        nowDuration.setGravity(Gravity.END);times.addView(nowDuration,weight(1,-2));
        transport.addView(times,lp(-1,-2));space(transport,compact?3:6);

        LinearLayout controls=row();controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(playerTransport("shuffle",player.shuffle,player.shuffle?"Shuffle on":"Shuffle off",
                ()->{if(player!=null){player.shuffle=!player.shuffle;player.save();refresh();}}),weight(1,48));
        controls.addView(playerTransport("prev",false,"Previous track",()->{if(player!=null){beginPlayback();player.previous();}}),weight(1,48));
        int playSize=compact?54:64;
        LinearLayout play=row();play.setGravity(Gravity.CENTER);
        int onPlay=customPalette?ON_HIGHLIGHT:CHARCOAL;
        play.setBackground(glossyControl(SOFT,onPlay,playSize/2f));if(glassEffect)play.setElevation(dp(3));
        play.addView(new Glyph(playing()?"pause":"play",onPlay),lp(compact?26:30,compact?26:30));
        click(play,this::playToggle,playing()?"Pause":"Play");
        controls.addView(play,lp(playSize,playSize));
        controls.addView(playerTransport("next",false,"Next track",()->{if(player!=null){beginPlayback();player.next(false);}}),weight(1,48));
        controls.addView(playerTransport("repeat",player.repeat,player.repeat?"Repeat on":"Repeat off",
                ()->{if(player!=null){player.repeat=!player.repeat;player.save();refresh();}}),weight(1,48));
        transport.addView(controls,lp(-1,-2));details.addView(transport,lp(-1,-2));

    }
    private SeekBar playerVolumeSlider(TextView value){
        SeekBar volume=new SeekBar(this);volume.setMax(100);
        volume.setProgress(player==null?80:Math.round(player.volume*100));
        volume.setEnabled(player!=null&&!player.fixedAppVolume());
        volume.setPadding(dp(1),0,dp(1),0);
        volume.setProgressTintList(android.content.res.ColorStateList.valueOf(LAV));
        volume.setThumbTintList(android.content.res.ColorStateList.valueOf(SOFT));
        volume.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(LINE));
        volume.setContentDescription("Player volume");
        volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int p,boolean fromUser){
                value.setText(p+"%");if(fromUser&&player!=null)player.setVolume(p/100f);
            }
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
        });
        return volume;
    }
    private LinearLayout playerTransport(String icon,boolean active,String accessibility,Runnable action){
        LinearLayout wrapper=row();wrapper.setGravity(Gravity.CENTER);
        LinearLayout holder=row();holder.setGravity(Gravity.CENTER);
        if(active)holder.setBackground(glassChip(themeSurface(0xff484553,.19f),13));
        int color=active?SOFT:("prev".equals(icon)||"next".equals(icon)?TEXT:MUTED);
        int size=("prev".equals(icon)||"next".equals(icon))?24:21;
        holder.addView(new Glyph(icon,color),lp(size,size));wrapper.addView(holder,lp(36,40));
        click(wrapper,action,accessibility);return wrapper;
    }
    private void wireSeek(SeekBar bar){bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int progress,boolean user){if(user&&nowTime!=null&&player!=null)nowTime.setText(formatTime((int)((long)player.duration()*progress/1000)));}public void onStartTrackingTouch(SeekBar b){userSeeking=true;}public void onStopTrackingTouch(SeekBar b){userSeeking=false;if(player!=null&&player.ready)player.seek((int)((long)player.duration()*b.getProgress()/1000));}});}
    private void updateProgress(){
        if(player==null||userSeeking)return;int d=player.duration(),p=player.position(),n=d>0?(int)((long)p*1000/d):0;if(miniSeek!=null){miniSeek.setProgress(n);miniSeek.setEnabled(player.ready);}if(seek!=null){seek.setProgress(n);seek.setEnabled(player.ready);}if(nowTime!=null)nowTime.setText(formatTime(p));if(nowDuration!=null)nowDuration.setText(formatTime(d));}
    private String formatTime(int ms){int s=Math.max(0,ms/1000);return String.format(Locale.US,"%d:%02d",s/60,s%60);}
    // Settings ---------------------------------------------------------------
    private void applyScreenPreference(){
        if(keepScreenAwake&&playing())getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void saveUiSettings(){
        uiPrefs.edit().putBoolean("keep_screen_awake",keepScreenAwake).putBoolean("glass_effect",glassEffect).apply();
        applyScreenPreference();
    }

    private interface SettingChange {void changed(boolean enabled);}

    private LinearLayout settingsSection(String title){
        TextView label=text(title,13,SOFT,true);
        label.setPadding(dp(3),0,0,0);
        body.addView(label,lp(-1,-2));
        space(body,9);
        LinearLayout card=column();
        card.setBackground(bordered(PANEL,17,LINE));
        card.setPadding(dp(13),dp(3),dp(13),dp(3));
        body.addView(card,lp(-1,-2));
        space(body,23);
        return card;
    }

    private LinearLayout settingIcon(String glyph){
        LinearLayout icon=row();
        icon.setGravity(Gravity.CENTER);
        icon.setBackground(glassChip(themeSurface(0xff403d49,.15f),11));
        icon.addView(new Glyph(glyph,SOFT),lp(20,20));
        return icon;
    }

    private LinearLayout settingRow(LinearLayout card,String glyph,String title,String description){
        if(card.getChildCount()>0)addLine(card);
        LinearLayout r=row();
        r.setMinimumHeight(dp(67));
        r.setPadding(0,dp(12),0,dp(12));
        r.addView(settingIcon(glyph),lp(36,36));
        gap(r,12);
        LinearLayout words=column();
        words.addView(text(title,15,TEXT,true),lp(-1,-2));
        if(description!=null&&!description.isEmpty()){
            space(words,5);
            words.addView(text(description,12,MUTED,false),lp(-1,-2));
        }
        r.addView(words,weight(1,-2));
        card.addView(r,lp(-1,-2));
        return r;
    }

    private void settingSwitch(LinearLayout card,String icon,String title,String desc,boolean selected,
                               boolean available,SettingChange listener){
        LinearLayout r=settingRow(card,icon,title,desc);
        gap(r,9);
        Switch sw=new Switch(this);
        sw.setShowText(false);
        sw.setChecked(selected);
        sw.setEnabled(available);
        int[][] states={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{customPalette?ON_ACCENT:0xffe5e0ef,MUTED}));
        sw.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{customPalette?LAV:0xff827b97,customPalette?LINE:0xff55535b}));
        sw.setContentDescription(title);
        sw.setOnCheckedChangeListener((b,on)->listener.changed(on));
        r.addView(sw,lp(-2,-2));
        if(available)r.setOnClickListener(v->sw.setChecked(!sw.isChecked()));
    }

    private TextView settingAction(LinearLayout card,String icon,String title,String desc,String value,Runnable action){
        LinearLayout r=settingRow(card,icon,title,desc);
        TextView status=text(value==null?"":value,13,SOFT,true);
        status.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        if(value!=null){
            gap(r,8);
            r.addView(status,lp(-2,-2));
        }
        gap(r,7);
        r.addView(new Glyph("chevron",MUTED),lp(17,17));
        click(r,action,title);
        return status;
    }

    private void confirmClearLibrary(){
        if(player==null||player.tracks.isEmpty()){message("Your library is empty.");return;}
        new AlertDialog.Builder(this)
                .setTitle("Clear music library?")
                .setMessage("All tracks and favorites will be removed from Lavender Music. Original audio files will not be deleted.")
                .setNegativeButton("Cancel",null)
                .setPositiveButton("Clear library",(dialog,which)->{
                    if(player!=null){player.clear();message("Library cleared.");}
                }).show();
    }

    private interface SoundValue {void changed(int value);}
    private String gainLabel(double db){return String.format(Locale.US,"%+.1f dB",db);}
    private String freqLabel(double hz){return hz>=1000?String.format(Locale.US,"%.2f kHz",hz/1000):Math.round(hz)+" Hz";}
    private void soundSlider(LinearLayout target,String name,int max,int progress,
                             java.util.function.IntFunction<String> format,SoundValue setter){
        LinearLayout line=row();
        line.addView(text(name,14,TEXT,true),weight(1,-2));
        TextView value=text(format.apply(progress),13,SOFT,true);
        line.addView(value,lp(-2,-2));target.addView(line,lp(-1,-2));
        SeekBar slider=new SeekBar(this);
        slider.setMax(max);slider.setProgress(progress);
        slider.setContentDescription(name);
        slider.setProgressTintList(android.content.res.ColorStateList.valueOf(LAV));
        slider.setThumbTintList(android.content.res.ColorStateList.valueOf(SOFT));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int p,boolean fromUser){
                value.setText(format.apply(p));if(fromUser)setter.changed(p);
            }
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
        });
        target.addView(slider,lp(-1,34));space(target,6);
    }
    private String soundName(int mode){
        return mode==SoundDsp.EQ?"Equalizer":mode==SoundDsp.PEQ?"Parametric EQ (PEQ)":"MSEB-style sound tuning";
    }
    private void showSoundEditor(int mode){
        if(player==null){message("Waiting for playback service.");return;}
        if(mode!=SoundDsp.EQ&&!player.hiByDevice)return;
        final SoundDsp.Config c=player.soundSettings();
        final ScrollView sc=new ScrollView(this);sc.setFillViewport(true);
        LinearLayout content=column();content.setPadding(dp(18),dp(14),dp(18),dp(15));
        content.setBackgroundColor(PANEL);sc.addView(content);
        String detail=mode==SoundDsp.EQ?"10-band graphic EQ · ±12 dB":
                mode==SoundDsp.PEQ?"Five independent filters · bell and shelf":
                        "Lavender's original tonal controls. Not HiBy's proprietary MSEB engine.";
        content.addView(text(detail,13,MUTED,false),lp(-1,-2));space(content,12);
        if(player.bitPerfectMode){
            content.addView(text("Turn off bit-perfect mode in Settings to activate sound processing.",13,SOFT,true),lp(-1,-2));
            space(content,10);
        }
        settingSwitch(content,"wave","Enable "+soundName(mode),null,c.on[mode],!player.bitPerfectMode,on->{
            c.on[mode]=on;if(player!=null&&!player.updateSound(c)){c.on[mode]=false;message("Disable bit-perfect mode first.");}
        });
        space(content,10);
        View graph=new View(this){
            private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas){
                super.onDraw(canvas);
                int width=getWidth(),height=getHeight();
                float inset=dp(15),mid=height/2f,span=Math.max(1,width-2*inset);
                paint.setColor(LINE);paint.setStrokeWidth(dp(1));
                canvas.drawLine(inset,mid,width-inset,mid,paint);
                double[] values=mode==SoundDsp.EQ?c.eq:mode==SoundDsp.PEQ?c.gain:c.tone;
                float step=span/(values.length),limit=mode==SoundDsp.TONE?6:12;
                for(int i=0;i<values.length;i++){
                    float x=inset+(i+.5f)*step,dy=(float)(values[i]/limit)*(mid-dp(10));
                    paint.setColor(LAV);canvas.drawRoundRect(x-step*.18f,Math.min(mid,mid-dy)-dp(1),x+step*.18f,Math.max(mid,mid-dy)+dp(1),dp(3),dp(3),paint);
                    paint.setColor(SOFT);canvas.drawCircle(x,mid-dy,dp(3),paint);
                }
            }
        };
        graph.setContentDescription("Visual overview of individual filter gains");
        graph.setBackground(bordered(CARD,12,LINE));content.addView(graph,lp(-1,82));space(content,12);
        Runnable apply=()->{graph.invalidate();if(player!=null)player.updateSound(c);};
        if(mode==SoundDsp.EQ){
            final AlertDialog[] reference=new AlertDialog[1];
            LinearLayout options=column();
            options.setBackground(bordered(CARD,14,LINE));options.setPadding(dp(10),0,dp(10),0);
            settingAction(options,"music","Equalizer preset","14 listening profiles",c.presetName(),()->{
                new AlertDialog.Builder(this).setTitle("Choose equalizer preset")
                        .setItems(SoundDsp.PRESET_NAMES,(dialog,which)->{
                            c.preset(which);apply.run();
                            if(reference[0]!=null)reference[0].dismiss();showSoundEditor(mode);
                        }).setNegativeButton("Cancel",null).show();
            });
            settingAction(options,"wave","Additional effects","Tone, stereo, room & dynamics",
                    c.extraCount()==0?"Off":c.extraCount()+" set",()->{
                        if(reference[0]!=null)reference[0].dismiss();showExtraEffects();
                    });
            content.addView(options,lp(-1,-2));space(content,14);
            content.addView(text("Frequency bands",15,TEXT,true));space(content,10);
            for(int i=0;i<SoundDsp.EQ_HZ.length;i++){
                final int k=i;int hz=SoundDsp.EQ_HZ[i];
                soundSlider(content,hz>=1000?String.format(Locale.US,"%d kHz",hz/1000):hz+" Hz",48,(int)Math.round((c.eq[k]+12)*2),
                        p->gainLabel(p/2.0-12),p->{c.eq[k]=p/2.0-12;apply.run();});
            }
            soundSlider(content,"Shared preamp",48,(int)Math.round((c.preamp+24)*2),
                    p->gainLabel(p/2.0-24),p->{c.preamp=p/2.0-24;apply.run();});
            content.addView(text("Automatic boost headroom is also applied. Preamp affects all enabled Lavender filters.",12,MUTED,false),lp(-1,-2));
            reference[0]=soundDialog(mode,sc,c,apply);return;
        }else if(mode==SoundDsp.PEQ){
            for(int i=0;i<5;i++){
                final int k=i;
                LinearLayout band=column();band.setBackground(bordered(CARD,12,LINE));band.setPadding(dp(12),dp(12),dp(12),dp(7));content.addView(band,lp(-1,-2));
                band.addView(text("Filter "+(i+1),15,TEXT,true));space(band,6);
                Spinner type=new Spinner(this);
                android.widget.ArrayAdapter<String> choices=new android.widget.ArrayAdapter<>(this,android.R.layout.simple_spinner_item,new String[]{"Bell / peaking","Low shelf","High shelf"});
                choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);type.setAdapter(choices);type.setSelection(c.type[k]);band.addView(type,lp(-1,42));
                TextView qNote=text("Q adjusts bell bandwidth; shelves have a fixed smooth slope.",11,MUTED,false);
                type.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                    public void onItemSelected(android.widget.AdapterView<?> parent,View view,int pos,long id){
                        if(c.type[k]!=pos){c.type[k]=pos;apply.run();}
                    }
                    public void onNothingSelected(android.widget.AdapterView<?> parent){}
                });
                space(band,6);
                soundSlider(band,"Frequency",300,(int)Math.round(100*Math.log10(c.freq[k]/20)),p->freqLabel(20*Math.pow(10,p/100.0)),
                        p->{c.freq[k]=20*Math.pow(10,p/100.0);apply.run();});
                soundSlider(band,"Gain",48,(int)Math.round((c.gain[k]+12)*2),p->gainLabel(p/2.0-12),
                        p->{c.gain[k]=p/2.0-12;apply.run();});
                soundSlider(band,"Q",98,(int)Math.round(c.q[k]*10-2),p->String.format(Locale.US,"%.1f",(p+2)/10.0),
                        p->{c.q[k]=(p+2)/10.0;apply.run();});
                band.addView(qNote,lp(-1,-2));space(content,10);
            }
        }else{
            for(int i=0;i<SoundDsp.TONE_NAMES.length;i++){
                final int k=i;
                soundSlider(content,SoundDsp.TONE_NAMES[k],24,(int)Math.round((c.tone[k]+6)*2),
                        p->gainLabel(p/2.0-6),p->{c.tone[k]=p/2.0-6;apply.run();});
            }
            content.addView(text("If the device's own sound enhancement is active, avoid stacking the same tuning twice.",12,MUTED,false),lp(-1,-2));
        }
        soundDialog(mode,sc,c,apply);
    }
    private LinearLayout extraGroup(LinearLayout parent,String title,String desc){
        LinearLayout card=column();
        card.setBackground(bordered(CARD,14,LINE));
        card.setPadding(dp(13),dp(14),dp(13),dp(6));
        card.addView(text(title,16,TEXT,true));space(card,5);
        card.addView(text(desc,12,MUTED,false));space(card,14);
        parent.addView(card,lp(-1,-2));space(parent,12);
        return card;
    }
    private void extraGain(LinearLayout group,SoundDsp.Config config,int key,String label,int max,boolean reduction,Runnable apply){
        soundSlider(group,label,max*2,(int)Math.round(config.extra[key]*2),
                p->p==0?"Off":gainLabel((reduction?-1:1)*p/2.0),
                p->{config.extra[key]=p/2.0;apply.run();});
    }
    private void showExtraEffects(){
        if(player==null){message("Waiting for playback service.");return;}
        SoundDsp.Config c=player.soundSettings();
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);
        LinearLayout content=column();content.setPadding(dp(16),dp(14),dp(16),dp(14));
        content.setBackgroundColor(PANEL);sc.addView(content);
        content.addView(text("Shape your music beyond the ten frequency bands.",13,MUTED,false),lp(-1,-2));space(content,10);
        TextView state=text("",13,SOFT,true);
        Runnable apply=()->{
            state.setText((c.on[SoundDsp.EQ]?"Enabled":"Equalizer off")+" · "+c.extraCount()+" custom effects");
            if(player!=null)player.updateSound(c);
        };
        if(player.bitPerfectMode){
            content.addView(text("Bit-perfect mode is on. Disable it before activating effects.",13,SOFT,true));space(content,10);
        }
        settingSwitch(content,"wave","Enable equalizer","Extra effects follow this switch",c.on[SoundDsp.EQ],!player.bitPerfectMode,on->{
            c.on[SoundDsp.EQ]=on;apply.run();
        });
        state.setText((c.on[SoundDsp.EQ]?"Enabled":"Equalizer off")+" · "+c.extraCount()+" custom effects");
        content.addView(state,lp(-1,-2));space(content,12);

        LinearLayout tone=extraGroup(content,"Tone shaping","Adjust bass, brightness and the presence of vocals.");
        extraGain(tone,c,SoundDsp.BASS,"Bass boost",9,false,apply);
        extraGain(tone,c,SoundDsp.TREBLE,"Treble boost",9,false,apply);
        extraGain(tone,c,SoundDsp.VOCAL,"Vocal enhancement",6,false,apply);
        extraGain(tone,c,SoundDsp.HARSHNESS,"Harshness reduction",6,true,apply);
        extraGain(tone,c,SoundDsp.LOUDNESS,"Loudness contour",6,false,apply);
        tone.addView(text("Loudness contour adds a bass/treble curve; it is not volume normalization.",12,MUTED,false));space(tone,8);

        LinearLayout stereo=extraGroup(content,"Stereo & headphones","Adjust the soundstage and left/right presentation. Stereo tracks only.");
        soundSlider(stereo,"Stereo width",150,(int)Math.round(c.extra[SoundDsp.WIDTH]),
                p->p==0?"Mono":p==100?"Original":p+"%",
                p->{c.extra[SoundDsp.WIDTH]=p;apply.run();});
        soundSlider(stereo,"Headphone crossfeed",40,(int)Math.round(c.extra[SoundDsp.CROSSFEED]),
                p->p==0?"Off":p+"%",
                p->{c.extra[SoundDsp.CROSSFEED]=p;apply.run();});
        soundSlider(stereo,"Channel balance",200,(int)Math.round(c.extra[SoundDsp.BALANCE]+100),
                p->p==100?"Center":(p<100?"L ":"R ")+Math.abs(p-100)+"%",
                p->{c.extra[SoundDsp.BALANCE]=p-100;apply.run();});

        LinearLayout dynamics=extraGroup(content,"Dynamics & space","Control peaks or add a subtle room-like atmosphere.");
        soundSlider(dynamics,"Dynamic range compression",100,(int)Math.round(c.extra[SoundDsp.COMPRESS]),
                p->p==0?"Off":p+"%",
                p->{c.extra[SoundDsp.COMPRESS]=p;apply.run();});
        dynamics.addView(text("Reduces louder peaks without adding makeup gain.",12,MUTED,false));space(dynamics,10);
        soundSlider(dynamics,"Room ambience",35,(int)Math.round(c.extra[SoundDsp.ROOM]),
                p->p==0?"Off":p+"%",
                p->{c.extra[SoundDsp.ROOM]=p;apply.run();});
        dynamics.addView(text("Short early reflections, not a long reverb tail.",12,MUTED,false));space(dynamics,8);

        content.addView(text("These effects use Lavender PCM DSP. Android playback fallback may support graphic EQ bands only. Automatic boost headroom and bit-perfect bypass still apply.",12,MUTED,false),lp(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this)
                .setTitle("Additional effects").setView(sc)
                .setNeutralButton("Reset",(d,w)->{c.resetExtra();apply.run();showExtraEffects();})
                .setPositiveButton("Done",(d,w)->showSoundEditor(SoundDsp.EQ)).create();
        dialog.setOnCancelListener(d->showSoundEditor(SoundDsp.EQ));dialog.show();
    }
    private AlertDialog soundDialog(int mode,ScrollView sc,SoundDsp.Config c,Runnable apply){
        AlertDialog d=new AlertDialog.Builder(this).setTitle(soundName(mode)).setView(sc)
                .setNeutralButton("Reset",(dialog,which)->{c.reset(mode);if(mode==SoundDsp.EQ)c.preamp=0;apply.run();showSoundEditor(mode);})
                .setPositiveButton("Done",null).create();
        d.show();return d;
    }
    private void renderSettings(){
        TextView intro=text("Personalize your listening experience.",14,MUTED,false);
        intro.setPadding(dp(3),dp(3),0,0);
        body.addView(intro,lp(-1,-2));
        space(body,23);

        LinearLayout playback=settingsSection("Playback");
        settingSwitch(playback,"shuffle","Shuffle","Randomize track order",player!=null&&player.shuffle,player!=null,
                on->{if(player!=null){player.shuffle=on;player.save();}});
        settingSwitch(playback,"repeat","Repeat","Loop the selected music collection",player!=null&&player.repeat,player!=null,
                on->{if(player!=null){player.repeat=on;player.save();}});
        settingSwitch(playback,"screen","Keep screen awake","While music is playing",keepScreenAwake,true,
                on->{keepScreenAwake=on;saveUiSettings();});

        LinearLayout audio=settingsSection("Audio");
        LinearLayout v=settingRow(audio,"volume","Player volume",null);
        TextView value=text(player!=null&&player.fixedAppVolume()?"DAC":Math.round((player==null?.8f:player.volume)*100)+"%",13,SOFT,true);
        v.addView(value,lp(-2,-2));
        SeekBar volumeBar=new SeekBar(this);
        volumeBar.setMax(100);
        volumeBar.setProgress(Math.round((player==null?.8f:player.volume)*100));
        volumeBar.setEnabled(player!=null&&!player.fixedAppVolume());
        volumeBar.setContentDescription("Player volume");
        volumeBar.setProgressTintList(android.content.res.ColorStateList.valueOf(LAV));
        volumeBar.setThumbTintList(android.content.res.ColorStateList.valueOf(SOFT));
        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){
                value.setText(progress+"%");
                if(fromUser&&player!=null)player.setVolume(progress/100f);
            }
            public void onStartTrackingTouch(SeekBar bar){}
            public void onStopTrackingTouch(SeekBar bar){}
        });
        audio.addView(volumeBar,lp(-1,40));
        space(audio,6);

        LinearLayout effects=settingsSection("Sound effects");
        SoundDsp.Config fx=player==null?new SoundDsp.Config():player.soundSettings();
        settingAction(effects,"wave","Equalizer","10 bands · presets & extra effects",fx.on[SoundDsp.EQ]?"On":"Off",()->showSoundEditor(SoundDsp.EQ));
        if(player!=null&&player.hiByDevice){
            settingAction(effects,"wave","Parametric EQ (PEQ)","5 configurable filters",fx.on[SoundDsp.PEQ]?"On":"Off",()->showSoundEditor(SoundDsp.PEQ));
            settingAction(effects,"wave","MSEB-style sound tuning","Original tonal controls",fx.on[SoundDsp.TONE]?"On":"Off",()->showSoundEditor(SoundDsp.TONE));
            settingRow(effects,"info","HiBy device detected","Extended sound controls available");
        }
        settingRow(effects,"info","Processing status",player==null?"Waiting for playback":player.soundStatus());
        TextView soundNote=text("Effects use the app's PCM driver when available. Android fallback may support graphic EQ only. Bit-perfect mode bypasses all app effects.",12,MUTED,false);
        soundNote.setPadding(dp(3),dp(0),dp(3),dp(12));effects.addView(soundNote,lp(-1,-2));

        LinearLayout hifi=settingsSection("Hi-Res & Hi-Fi");
        settingAction(hifi,"wave","Audio driver","Auto, Android or source-rate PCM; effects may select PCM",
                player==null?"Auto detect":player.driverChoice(),this::chooseAudioDriver);
        settingRow(hifi,"disc","Driver status",player==null?"Waiting for playback":player.driverStatus());
        settingRow(hifi,"info","Hi-Res driver flag",player==null?"Standby":player.driverFlag());
        settingRow(hifi,"wave","Source detection",player==null?"No track selected":player.sourceFlag());
        settingAction(hifi,"disc","PCM audio format","Auto preserves decoded format; manual format converts PCM",
                player==null?"Auto":player.pcmEncodingChoice(),this::choosePcmFormat);
        settingSwitch(hifi,"disc","USB DAC source-rate preference",
                Build.VERSION.SDK_INT>=34?"Request a matching USB mixer configuration":"Requires Android 14 or later",
                player!=null&&player.usbSourceRate,player!=null&&player.driverMode!=0&&Build.VERSION.SDK_INT>=34,
                on->{if(player!=null)player.setUsbSourceRate(on);});
        settingSwitch(hifi,"wave","Bit-perfect mode",
                Build.VERSION.SDK_INT>=34?"Request supported USB bit-perfect PCM; disables sound effects and upsampling":"Requires Android 14+ and a compatible USB DAC",
                player!=null&&player.bitPerfectMode,player!=null&&Build.VERSION.SDK_INT>=34,
                this::changeBitPerfect);
        settingRow(hifi,"info","Bit-perfect status",player==null?"Off":player.bitPerfectStatus());
        settingAction(hifi,"wave","Upsampling","Windowed-sinc PCM interpolation, up to 384 kHz",
                player==null?"Off":player.upsampleChoice(),this::chooseUpsampling);
        settingRow(hifi,"info","Upsampling status",player==null?"Off":player.upsampleStatus());

        LinearLayout diagnostics=settingsSection("Output & diagnostics");
        settingAction(diagnostics,"info","Source audio information",
                player==null?"No track selected":player.sourceResolution(),null,this::showAudioDetails);
        settingRow(diagnostics,"disc","Decoded PCM format",player==null?"Not initialized":player.decodedFormat());
        settingRow(diagnostics,"info","Decoder resolution",player==null?"Not reported":player.decoderQuality());
        settingRow(diagnostics,"disc","Audio output stream format",player==null?"Not initialized":player.streamFormat());
        settingRow(diagnostics,"volume","Current output",player==null?"Not playing":player.outputRoute());
        settingRow(diagnostics,"wave","Android native / optimal sample rate",player==null?"Unavailable":player.androidSampleRate());
        settingRow(diagnostics,"wave","Direct playback capability",player==null?"Not checked":player.directStatus());
        settingRow(diagnostics,"wave","Supported route sample rates",player==null?"Unavailable":player.routeCapabilities());
        settingRow(diagnostics,"disc","Supported route PCM formats",player==null?"Unavailable":player.routeFormats());
        settingRow(diagnostics,"wave","USB mixer preference",player==null?"Off":player.usbPreferenceStatus());
        settingRow(diagnostics,"info","PCM buffer health",player==null?"Not reported":player.bufferStatus());
        TextView note=text("PCM stream format and the Android optimal rate do not measure the physical DAC output. Internal drivers and Bluetooth may still resample. USB bit-perfect availability depends on the device and exact format. Upsampling does not add musical detail.",12,MUTED,false);
        note.setPadding(dp(3),dp(10),dp(3),dp(12));diagnostics.addView(note,lp(-1,-2));

        LinearLayout library=settingsSection("Music library");
        settingAction(library,"plus","Add audio files","Choose songs from your device",null,this::importFiles);
        settingAction(library,"folder","Add folders","Device & SD card folders",null,this::importFolder);
        settingAction(library,"music","View library","Browse your offline collection",count()+" tracks",()->setTab("Library"));
        settingAction(library,"repeat","Refresh music tags",player!=null&&player.scanningLibraryTags()?player.tagScanStatus():"Read track, album, artist and genre information",
                player!=null&&player.scanningLibraryTags()?"Scanning":null,()->{
                    if(player!=null){if(player.scanningLibraryTags())message("Metadata scan already running.");else{player.refreshLibraryTags(true);message("Refreshing music tags.");refresh();}}
                });
        settingAction(library,"trash","Clear library","Remove entries, not your audio files",null,this::confirmClearLibrary);

        LinearLayout appearance=settingsSection("Appearance");
        settingSwitch(appearance,"glass","Glass effect","Translucent surfaces and soft ambient lighting",glassEffect,true,on->{
            glassEffect=on;saveUiSettings();refresh();
        });
        settingAction(appearance,"palette","Customize palette","Choose your own app colors",null,this::showPaletteEditor);
        LinearLayout swatches=row();
        swatches.setPadding(dp(3),dp(6),dp(3),dp(6));
        for(int color:new int[]{BG,PANEL,LAV,SOFT}){
            View swatch=new View(this);
            swatch.setBackground(solidBorder(color,8,LINE));
            LinearLayout.LayoutParams params=weight(1,33);
            params.setMargins(0,0,dp(7),0);
            swatches.addView(swatch,params);
        }
        appearance.addView(swatches,lp(-1,-2));
        TextView currentTheme=text(customPalette?"Personal palette":"Smoky Lavender",12,MUTED,false);
        currentTheme.setPadding(dp(3),0,0,dp(9));
        appearance.addView(currentTheme,lp(-1,-2));
        if(customPalette)settingAction(appearance,"repeat","Restore original theme","Return to Smoky Lavender",null,()->{
            savePalette(DEFAULT_PALETTE);
            message("Original theme restored.");
        });

        LinearLayout about=settingsSection("About");
        String version="1.0";
        try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception ignored){}
        settingRow(about,"info","Lavender Music","Version "+version+" · Offline music player");
    }

    // Appearance and personal color palettes --------------------------------
    private static int mixColor(int from,int to,float amount){
        float a=Math.max(0,Math.min(1,amount));
        return Color.rgb(Math.round(Color.red(from)+(Color.red(to)-Color.red(from))*a),
                Math.round(Color.green(from)+(Color.green(to)-Color.green(from))*a),
                Math.round(Color.blue(from)+(Color.blue(to)-Color.blue(from))*a));
    }
    private static double linearChannel(int value){
        double c=value/255.0;
        return c<=.04045?c/12.92:Math.pow((c+.055)/1.055,2.4);
    }
    private static double luminance(int color){
        return .2126*linearChannel(Color.red(color))+.7152*linearChannel(Color.green(color))+.0722*linearChannel(Color.blue(color));
    }
    private static double contrast(int a,int b){
        double x=luminance(a),y=luminance(b);
        return (Math.max(x,y)+.05)/(Math.min(x,y)+.05);
    }
    private static int readableOn(int bg){
        return contrast(Color.WHITE,bg)>=contrast(Color.BLACK,bg)?Color.WHITE:Color.BLACK;
    }
    // Progressively blend a foreground toward a readable neutral.
    private static int fitForeground(int color,int target,double ratio,int... backgrounds){
        for(int i=0;i<=20;i++){
            int candidate=mixColor(color,target,i/20f);
            boolean good=true;
            for(int background:backgrounds)if(contrast(candidate,background)<ratio){good=false;break;}
            if(good)return candidate;
        }
        return target;
    }
    private static int safeSurface(int color,int bg,int text){
        // Keep surface colors only as different as common text readability allows.
        for(int i=0;i<=20;i++){
            int candidate=mixColor(color,bg,i/20f);
            if(contrast(text,candidate)>=4.5)return candidate;
        }
        return bg;
    }
    private static final class ThemeColors {
        int bg,panel,card,line,accent,highlight,text,muted,onAccent,onHighlight;
        boolean original;
        ThemeColors(int[] palette){
            original=Arrays.equals(palette,DEFAULT_PALETTE);
            if(original){
                bg=0xff222224;panel=0xff303034;card=0xff353439;line=0xff444249;
                accent=0xff7c788c;highlight=0xffc6c1d2;text=0xfff1eff2;muted=0xffaaa7b1;
                onAccent=0xfff1eff2;onHighlight=0xff302c38;
                return;
            }
            bg=palette[0];
            text=readableOn(bg);
            panel=safeSurface(palette[1],bg,text);
            // Limit tinted cards to a contrast-safe surface.
            card=safeSurface(mixColor(panel,palette[2],.08f),bg,text);
            int mostTinted=safeSurface(mixColor(panel,palette[2],.22f),bg,text);
            line=mixColor(panel,text,.23f);
            accent=fitForeground(palette[2],text,3.0,bg,panel,card,mostTinted);
            highlight=fitForeground(palette[3],text,4.5,bg,panel,card,mostTinted);
            muted=fitForeground(mixColor(panel,text,.68f),text,4.5,bg,panel,card,mostTinted);
            onAccent=readableOn(accent);onHighlight=readableOn(highlight);
        }
    }
    private void loadPalette(){
        int[] colors=DEFAULT_PALETTE.clone();
        for(int i=0;i<colors.length;i++)colors[i]=uiPrefs.getInt(PALETTE_KEYS[i],colors[i])|0xff000000;
        applyPalette(colors);
    }
    private void applyPalette(int[] colors){
        chosenPalette=colors.clone();
        ThemeColors c=new ThemeColors(chosenPalette);
        customPalette=!c.original;
        BG=c.bg;PANEL=c.panel;CARD=c.card;LINE=c.line;
        LAV=c.accent;SOFT=c.highlight;TEXT=c.text;MUTED=c.muted;
        ON_ACCENT=c.onAccent;ON_HIGHLIGHT=c.onHighlight;
    }
    private void savePalette(int[] colors){
        SharedPreferences.Editor editor=uiPrefs.edit();
        for(int i=0;i<colors.length;i++)editor.putInt(PALETTE_KEYS[i],colors[i]);
        editor.apply();
        applyPalette(colors);
        refresh();
    }
    private int themeSurface(int original,float accentAmount){
        if(!customPalette)return original;
        int tint=mixColor(PANEL,chosenPalette[2],accentAmount);
        return safeSurface(tint,BG,TEXT);
    }
    private int themeBorder(int original){return customPalette?LINE:original;}
    private void applyThemeChrome(){
        if(root==null)return;
        String key=glassEffect+":"+BG+":"+PANEL+":"+LAV+":"+SOFT+":"+LINE;
        if(!key.equals(chromeKey)){
            chromeKey=key;
            if(glassEffect){
                root.setBackground(new AmbientBackdrop(BG,chosenPalette[2],chosenPalette[3]));
                nav.setBackground(glassPanel(PANEL,0,LINE));
            }else{
                root.setBackgroundColor(BG);
                nav.setBackgroundColor(themeSurface(0xff29282c,.0f));
            }
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        View decor=getWindow().getDecorView();
        int flags=decor.getSystemUiVisibility();
        int mask=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        decor.setSystemUiVisibility((flags&~mask)|(readableOn(BG)==Color.BLACK?mask:0));
    }
    private void tintSwitch(Switch sw){
        if(!customPalette)return;
        int[][] states={{android.R.attr.state_checked},{}};
        sw.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{ON_ACCENT,MUTED}));
        sw.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{LAV,LINE}));
    }
    private static String hexColor(int color){return String.format(Locale.US,"#%06X",color&0xffffff);}
    private static int[] parsePalette(EditText[] fields){
        int[] result=new int[fields.length];
        for(int i=0;i<fields.length;i++){
            String value=fields[i].getText().toString().trim();
            if(value.startsWith("#"))value=value.substring(1);
            if(!value.matches("[0-9A-Fa-f]{6}"))return null;
            result[i]=Color.parseColor("#"+value);
        }
        return result;
    }

    private void showPaletteEditor(){
        // A dialog keeps unsaved input safe even if playback refreshes the Activity.
        ScrollView viewport=new ScrollView(this);
        viewport.setFillViewport(false);
        LinearLayout form=column();
        form.setPadding(dp(18),dp(4),dp(18),dp(12));
        viewport.addView(form,new ScrollView.LayoutParams(-1,-2));

        TextView instructions=text("Enter four hex colors, or start with a preset.",13,0xffc4c0cb,false);
        form.addView(instructions,lp(-1,-2));space(form,12);
        final String[] presetNames={"Current palette","Smoky Lavender","Midnight blue","Forest","Warm sand"};
        final int[][] presets={chosenPalette.clone(),DEFAULT_PALETTE.clone(),
                {0xff101a2a,0xff1c2c43,0xff5588cc,0xffa7d0ff},
                {0xff14231e,0xff253b32,0xff6d9f83,0xffc0e0c9},
                {0xfff2ede4,0xffe4d8c6,0xff9b6641,0xff71513c}};
        Spinner preset=new Spinner(this);
        ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,presetNames);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        preset.setAdapter(adapter);
        preset.setContentDescription("Color palette preset");
        form.addView(preset,lp(-1,44));space(form,12);

        // The mock card uses the exact calculated colors applied to the real app.
        LinearLayout preview=column();
        preview.setPadding(dp(14),dp(13),dp(14),dp(13));
        TextView previewHeading=text("Lavender Music",18,Color.WHITE,true);
        preview.addView(previewHeading,lp(-1,-2));space(preview,10);
        LinearLayout sample=row();sample.setPadding(dp(10),dp(10),dp(10),dp(10));
        LinearLayout labels=column();
        TextView previewTitle=text("Your music",14,Color.WHITE,true);
        TextView previewSub=text("Palette preview",12,0xffcccccc,false);
        labels.addView(previewTitle);space(labels,4);labels.addView(previewSub);
        sample.addView(labels,weight(1,-2));gap(sample,10);
        TextView previewPlay=text("Play",13,Color.WHITE,true);previewPlay.setGravity(Gravity.CENTER);
        sample.addView(previewPlay,lp(54,36));preview.addView(sample,lp(-1,-2));space(preview,10);
        LinearLayout previewColors=row();
        View[] chips=new View[4];
        for(int i=0;i<4;i++){chips[i]=new View(this);previewColors.addView(chips[i],weight(1,12));if(i<3)gap(previewColors,6);}
        preview.addView(previewColors,lp(-1,-2));
        form.addView(preview,lp(-1,-2));space(form,12);

        final EditText[] fields=new EditText[4];
        final View[] inputColors=new View[4];
        String[] names={"Background","Cards & surfaces","Primary accent","Highlight"};
        for(int i=0;i<4;i++){
            LinearLayout r=row();
            LinearLayout labelsColumn=column();
            labelsColumn.addView(text(names[i],13,0xffe7e4eb,true),lp(-1,-2));
            EditText edit=new EditText(this);
            edit.setSingleLine(true);edit.setTextSize(15);
            edit.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            edit.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
            edit.setHint("#RRGGBB");edit.setContentDescription(names[i]+" hex color");
            edit.setText(hexColor(chosenPalette[i]));
            fields[i]=edit;labelsColumn.addView(edit,lp(-1,44));
            r.addView(labelsColumn,weight(1,-2));gap(r,12);
            inputColors[i]=new View(this);
            r.addView(inputColors[i],lp(38,38));form.addView(r,lp(-1,-2));
        }
        TextView notice=text("Text colors are adjusted for readability.",12,0xffc4c0cb,false);
        form.addView(notice,lp(-1,-2));
        final Runnable updatePreview=()->{
            int[] palette=parsePalette(fields);
            if(palette==null){
                notice.setText("Enter a valid six-digit hex color in each field.");
                return;
            }
            ThemeColors c=new ThemeColors(palette);
            preview.setBackground(solidBorder(c.bg,14,c.line));
            previewHeading.setTextColor(c.text);
            sample.setBackground(solidBorder(c.panel,11,c.line));
            previewTitle.setTextColor(c.text);previewSub.setTextColor(c.muted);
            previewPlay.setBackground(solidBackground(c.accent,9));previewPlay.setTextColor(c.onAccent);
            int[] actual={c.bg,c.panel,c.accent,c.highlight};
            for(int i=0;i<4;i++){
                chips[i].setBackground(solidBorder(actual[i],4,c.line));
                inputColors[i].setBackground(solidBorder(palette[i],8,0xff65616c));
            }
            notice.setText("Preview uses automatic contrast adjustments where needed.");
        };
        for(EditText edit:fields)edit.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){updatePreview.run();}
            public void afterTextChanged(Editable e){}
        });
        preset.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onItemSelected(AdapterView<?> parent,View view,int position,long id){
                for(int i=0;i<4;i++)fields[i].setText(hexColor(presets[position][i]));
                updatePreview.run();
            }
            public void onNothingSelected(AdapterView<?> parent){}
        });
        updatePreview.run();
        form.setFocusableInTouchMode(true);form.requestFocus();
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Customize palette")
                .setView(viewport).setNegativeButton("Cancel",null).setPositiveButton("Apply palette",null).create();
        dialog.setOnShowListener(d->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                int[] palette=parsePalette(fields);
                if(palette==null){
                    notice.setText("Use six-digit hex colors, for example #7C788C.");
                    for(EditText edit:fields){
                        String value=edit.getText().toString().trim();
                        if(!value.matches("#?[0-9A-Fa-f]{6}")){
                            edit.setError("Use #RRGGBB");edit.requestFocus();break;
                        }
                    }
                    return;
                }
                savePalette(palette);
                dialog.dismiss();message("Palette applied.");
            });
        });
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
    }

    private void chooseAudioDriver(){
        if(player==null)return;
        String[] options={"Android system (MediaPlayer)","Auto detect (recommended)","Hi-Res PCM (AudioTrack)"};
        new AlertDialog.Builder(this).setTitle("Audio driver")
                .setSingleChoiceItems(options,player.driverMode,(dialog,which)->{
                    dialog.dismiss();if(player!=null)player.setDriverMode(which);
                }).setNegativeButton("Cancel",null).show();
    }
    private void choosePcmFormat(){
        if(player==null)return;
        String[] options=Build.VERSION.SDK_INT>=31?
                new String[]{"Auto / decoded format","16-bit PCM","24-bit PCM","32-bit PCM","32-bit float"}:
                new String[]{"Auto / decoded format","16-bit PCM","32-bit float"};
        int[] encodings=Build.VERSION.SDK_INT>=31?
                new int[]{0,android.media.AudioFormat.ENCODING_PCM_16BIT,android.media.AudioFormat.ENCODING_PCM_24BIT_PACKED,android.media.AudioFormat.ENCODING_PCM_32BIT,android.media.AudioFormat.ENCODING_PCM_FLOAT}:
                new int[]{0,android.media.AudioFormat.ENCODING_PCM_16BIT,android.media.AudioFormat.ENCODING_PCM_FLOAT};
        int selected=0;for(int i=0;i<encodings.length;i++)if(encodings[i]==player.preferredPcmEncoding)selected=i;
        new AlertDialog.Builder(this).setTitle("PCM audio format")
                .setSingleChoiceItems(options,selected,(dialog,which)->{
                    dialog.dismiss();if(player!=null)player.setPcmEncoding(encodings[which]);
                }).setNegativeButton("Cancel",null).show();
    }
    private void chooseUpsampling(){
        if(player==null)return;
        String[] options={"Off · source sample rate","2× sample rate","4× sample rate"};
        int chosen=player.upsampleFactor==4?2:player.upsampleFactor==2?1:0;
        new AlertDialog.Builder(this).setTitle("Upsampling")
                .setSingleChoiceItems(options,chosen,(dialog,which)->{
                    dialog.dismiss();
                    if(player!=null)player.setUpsample(which==2?4:which==1?2:1);
                }).setNegativeButton("Cancel",null).show();
    }
    private void changeBitPerfect(boolean on){
        if(player==null)return;
        if(!on){player.setBitPerfect(false);return;}
        new AlertDialog.Builder(this).setTitle("Enable USB bit-perfect mode?")
                .setMessage("First lower the volume on your DAC or amplifier. A compatible USB bit-perfect mixer can bypass app and Android volume controls. Sound effects and upsampling are turned off and PCM format is set to Auto. If the exact lossless PCM format is unsupported, normal playback remains available.")
                .setPositiveButton("Enable",(d,w)->{if(player!=null)player.setBitPerfect(true);})
                .setNegativeButton("Cancel",(d,w)->refresh())
                .setOnCancelListener(d->refresh()).show();
    }
    private void showAudioDetails(){
        new AlertDialog.Builder(this).setTitle("Audio information")
                .setMessage(player==null?"No track selected.":player.sourceDetails())
                .setPositiveButton("Close",null).show();
    }
    private static final int IMPORT_STORAGE_PERMISSION=183;
    private final ExecutorService importIo=Executors.newSingleThreadExecutor();
    private MusicFolderImport folderImporter;
    private MusicFolderImport.Job activeImport;
    private ImportPanel importPanel;
    private boolean importCanHide=false, importHidden=false;
    private MusicFolderImport.Snapshot importSnapshot;
    private MusicFolderImport.Result backgroundResult;
    private int backgroundAdded;
    private String backgroundImportError;
    private TextView importStatusLabel;
    private ProgressBar importStatusBar;
    private LinearLayout importStatusIndicator;
    private MusicFolderImport importer(){
        if(folderImporter==null)folderImporter=new MusicFolderImport(this);
        return folderImporter;
    }

    private void importFiles(){
        if(importing){showRunningImport();return;}
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("audio/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{startActivityForResult(i,IMPORT);}catch(Exception e){message("The file picker is unavailable.");}
    }
    private void openMusicPermissions(){
        try{startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:"+getPackageName())));}
        catch(Exception ignored){}
    }
    private void storageProblem(String reason){
        if(isFinishing()||isDestroyed())return;
        new AlertDialog.Builder(this).setTitle("Storage unavailable")
                .setMessage(reason+"\n\nCheck that storage is mounted and music access is allowed.")
                .setPositiveButton("Try again",(d,w)->accessDeviceStorage())
                .setNeutralButton("App permissions",(d,w)->openMusicPermissions())
                .setNegativeButton("Cancel",null).show();
    }
    private void accessDeviceStorage(){
        if(importing){showRunningImport();return;}
        if(player==null){message("Library is still loading.");return;}
        String permission=Build.VERSION.SDK_INT>=33?android.Manifest.permission.READ_MEDIA_AUDIO:android.Manifest.permission.READ_EXTERNAL_STORAGE;
        if(checkSelfPermission(permission)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{permission},IMPORT_STORAGE_PERMISSION);return;
        }
        showDeviceRoots();
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        super.onRequestPermissionsResult(request,permissions,results);
        if(request!=IMPORT_STORAGE_PERMISSION)return;
        if(results.length>0&&results[0]==android.content.pm.PackageManager.PERMISSION_GRANTED)showDeviceRoots();
        else new AlertDialog.Builder(this).setTitle("Audio access not granted")
                .setMessage("Allow music access in app permissions to browse device and SD card folders.")
                .setPositiveButton("App permissions",(d,w)->openMusicPermissions())
                .setNegativeButton("Cancel",null).show();
    }

    @Override protected void onActivityResult(int r,int result,Intent data){
        super.onActivityResult(r,result,data);
        if(result!=RESULT_OK||data==null)return;
        if(r!=IMPORT)return;
        LinkedHashSet<Uri> uris=new LinkedHashSet<>();if(data.getData()!=null)uris.add(data.getData());
        if(data.getClipData()!=null)for(int i=0;i<data.getClipData().getItemCount();i++){
            Uri u=data.getClipData().getItemAt(i).getUri();if(u!=null)uris.add(u);
        }
        if(uris.isEmpty())return;
        startImport(out->{
            for(Uri uri:uris){
                out.job.check();
                if(!"file".equals(uri.getScheme())&&!importer().persist(uri)){out.error();continue;}
                out.add(importer().picked(uri));
            }
        });
    }
    private interface Lookup<T>{T read(MusicFolderImport.Job job)throws Exception;}
    private interface LookupResult<T>{void show(T value);}

    private <T> void lookupFolders(String phase,Lookup<T> lookup,LookupResult<T> success,Runnable failure){
        MusicFolderImport.Job job=beginImport(phase,false);
        if(job==null)return;
        importIo.execute(()->{
            try{
                T result=lookup.read(job);job.check();
                handler.post(()->{if(endImport(job))success.show(result);});
            }catch(java.util.concurrent.CancellationException|android.os.OperationCanceledException ignored){}
            catch(Exception e){handler.post(()->{if(endImport(job))failure.run();});}
        });
    }
    private void showDeviceRoots(){
        lookupFolders("Detecting storage",job->importer().locations(),roots->{
            if(roots.isEmpty()){storageProblem("No accessible storage volumes were detected.");return;}
            String[] labels=new String[roots.size()];
            for(int i=0;i<labels.length;i++)labels[i]=roots.get(i).name;
            new AlertDialog.Builder(this).setTitle("Device & SD card folders")
                    .setItems(labels,(d,i)->showDeviceDirectory(roots.get(i),roots.get(i).root))
                    .setNegativeButton("Cancel",null).show();
        },()->storageProblem("Could not detect storage volumes."));
    }
    private void showDeviceDirectory(MusicFolderImport.Location location,java.io.File directory){
        lookupFolders("Opening "+directory.getName(),job->importer().subfolders(location.root,directory,job),folders->{
            LinearLayout contents=column();contents.setPadding(dp(18),dp(4),dp(18),dp(8));
            TextView path=text(location.name+"\n"+directory.getAbsolutePath(),12,MUTED,false);
            path.setMaxLines(3);path.setEllipsize(TextUtils.TruncateAt.MIDDLE);contents.addView(path,lp(-1,-2));
            space(contents,10);
            TextView hint=text("Tap a folder name to open it. Tick folders to select several at once.",12,MUTED,false);
            contents.addView(hint,lp(-1,-2));space(contents,8);
            ArrayList<CheckBox> checks=new ArrayList<>();
            ScrollView list=new ScrollView(this);LinearLayout rows=column();list.setFillViewport(false);list.addView(rows);
            if(folders.isEmpty()){TextView empty=text("No subfolders. Import this folder to scan its audio files.",13,TEXT,false);rows.addView(empty,lp(-1,-2));}
            CheckBox all=new CheckBox(this);all.setText("Select all subfolders");all.setTextColor(TEXT);
            all.setButtonTintList(android.content.res.ColorStateList.valueOf(SOFT));
            if(!folders.isEmpty())rows.addView(all,lp(-1,-2));
            final AlertDialog[] holder={null};
            final boolean[] bulk={false};
            Runnable update=()->{
                int count=0;for(CheckBox c:checks)if(c.isChecked())count++;
                if(holder[0]!=null){Button positive=holder[0].getButton(AlertDialog.BUTTON_POSITIVE);if(positive!=null){
                    positive.setEnabled(count>0);positive.setText(count==0?"Import selected":"Import ("+count+")");}}
                if(!bulk[0]){bulk[0]=true;all.setChecked(!checks.isEmpty()&&count==checks.size());bulk[0]=false;}
            };
            for(java.io.File f:folders){
                LinearLayout item=row();item.setPadding(0,dp(5),0,dp(5));
                CheckBox checkbox=new CheckBox(this);checkbox.setButtonTintList(android.content.res.ColorStateList.valueOf(SOFT));
                checkbox.setContentDescription("Select "+f.getName());checks.add(checkbox);item.addView(checkbox,lp(-2,48));
                LinearLayout open=row();open.setGravity(Gravity.CENTER_VERTICAL);
                open.addView(new Glyph("folder",SOFT),lp(20,20));gap(open,9);
                TextView label=text(f.getName(),14,TEXT,true);label.setMaxLines(2);
                open.addView(label,weight(1,-2));open.addView(new Glyph("chevron",MUTED),lp(18,18));
                item.addView(open,weight(1,48));click(open,()->{if(holder[0]!=null)holder[0].dismiss();showDeviceDirectory(location,f);},"Open "+f.getName());
                checkbox.setOnCheckedChangeListener((b,on)->{if(!bulk[0])update.run();});
                rows.addView(item,lp(-1,-2));
            }
            all.setOnCheckedChangeListener((b,on)->{
                if(bulk[0])return;bulk[0]=true;for(CheckBox c:checks)c.setChecked(on);bulk[0]=false;update.run();
            });
            contents.addView(list,lp(-1,Math.min(Math.min(dp(320),Math.max(dp(100),getResources().getDisplayMetrics().heightPixels/3)),dp(Math.max(74,(folders.size()+1)*52)))));
            AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Choose music folder")
                    .setView(contents)
                    .setPositiveButton("Import selected",(d,w)->{
                        ArrayList<java.io.File> selected=new ArrayList<>();
                        for(int i=0;i<checks.size();i++)if(checks.get(i).isChecked())selected.add(folders.get(i));
                        if(!selected.isEmpty())startImport(out->importer().discoverFiles(location.root,selected,out));
                    })
                    .setNeutralButton("Import folder",(d,w)->startImport(out->importer().discoverFiles(location.root,Collections.singletonList(directory),out)))
                    .setNegativeButton("Back",(d,w)->{
                        if(directory.equals(location.root)||directory.getParentFile()==null)showDeviceRoots();else showDeviceDirectory(location,directory.getParentFile());
                    }).create();
            holder[0]=dialog;dialog.show();update.run();
        },()->new AlertDialog.Builder(this).setTitle("Folder cannot be read")
                .setMessage("Check that storage is mounted and the app has music access, or choose another accessible folder.")
                .setPositiveButton("Browse storage",(d,w)->showDeviceRoots())
                .setNeutralButton("App permissions",(d,w)->openMusicPermissions())
                .setNegativeButton("Cancel",null).show());
    }

    private boolean hasBackgroundImportNotice(){
        return importHidden&&activeImport!=null || backgroundResult!=null || backgroundImportError!=null;
    }
    private void appendImportIndicator(){
        importStatusLabel=null;importStatusBar=null;importStatusIndicator=null;
        if(!hasBackgroundImportNotice())return;
        LinearLayout chip=column();chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(7),dp(5),dp(7),dp(5));chip.setBackground(bordered(CARD,11,LINE));
        importStatusLabel=text("Importing",11,SOFT,true);
        importStatusLabel.setGravity(Gravity.CENTER);importStatusLabel.setSingleLine(true);
        importStatusLabel.setEllipsize(TextUtils.TruncateAt.END);chip.addView(importStatusLabel,lp(-1,-2));
        space(chip,3);
        importStatusBar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        importStatusBar.setMax(100);importStatusBar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(SOFT));
        importStatusBar.setProgressTintList(android.content.res.ColorStateList.valueOf(SOFT));
        importStatusBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(LINE));
        chip.addView(importStatusBar,lp(-1,4));importStatusIndicator=chip;
        click(chip,this::openImportIndicator,"Show music import");
        LinearLayout.LayoutParams layout=lp(64,34);layout.setMargins(dp(4),0,dp(4),0);
        header.addView(chip,layout);updateImportIndicator();
    }
    private void updateImportIndicator(){
        if(importStatusLabel==null||importStatusBar==null||importStatusIndicator==null)return;
        if(importHidden&&activeImport!=null){
            MusicFolderImport.Snapshot snapshot=importSnapshot;
            importStatusBar.setVisibility(View.VISIBLE);
            if(snapshot!=null&&snapshot.determinate){
                int percent=snapshot.found<=0?100:(int)Math.min(100,(long)snapshot.processed*100/snapshot.found);
                importStatusLabel.setText("Import "+percent+"%");
                if(importStatusBar.isIndeterminate())importStatusBar.setIndeterminate(false);
                importStatusBar.setProgress(percent);
                importStatusIndicator.setContentDescription("Music import "+percent+" percent. Tap for details.");
            }else{
                importStatusLabel.setText(snapshot!=null&&snapshot.found>0?snapshot.found+" found":"Importing");
                if(!importStatusBar.isIndeterminate())importStatusBar.setIndeterminate(true);
                importStatusIndicator.setContentDescription("Music import scanning folders. Tap for details.");
            }
        }else{
            importStatusBar.setVisibility(View.GONE);
            importStatusLabel.setText(backgroundImportError!=null?"Import issue":"Import done");
            importStatusIndicator.setContentDescription(backgroundImportError!=null?"Import issue. Tap for details.":"Import finished. Tap for summary.");
        }
    }
    private void openImportIndicator(){
        if(activeImport!=null&&importCanHide){showRunningImport();return;}
        MusicFolderImport.Result result=backgroundResult;
        int added=backgroundAdded;String error=backgroundImportError;
        backgroundResult=null;backgroundImportError=null;backgroundAdded=0;refreshHeader();
        if(error!=null)storageProblem(error);
        else if(result!=null)showImportResult(result,added);
    }
    private void showRunningImport(){
        if(importCanHide&&activeImport!=null&&importPanel!=null&&!isFinishing()&&!isDestroyed()){
            if(importHidden){
                importHidden=false;refreshHeader();importPanel.show();
            }else if(!importPanel.dialog.isShowing())importPanel.show();
        }else message("Import already in progress.");
    }
    private void hideImport(MusicFolderImport.Job job){
        if(job!=activeImport||!importCanHide||importPanel==null||isFinishing()||isDestroyed())return;
        importHidden=true;
        importPanel.dismiss(); // dismiss is not cancel: worker and job continue.
        refreshHeader();
    }
    private MusicFolderImport.Job beginImport(String phase,boolean canHide){
        if(importing){showRunningImport();return null;}
        if(player==null){message("Library is still loading.");return null;}
        importing=true;importCanHide=canHide;importHidden=false;importSnapshot=null;
        backgroundResult=null;backgroundAdded=0;backgroundImportError=null;
        MusicFolderImport.Job job=new MusicFolderImport.Job();activeImport=job;
        importPanel=new ImportPanel(job,phase,canHide);refreshHeader();importPanel.show();return job;
    }
    private boolean endImport(MusicFolderImport.Job job){
        if(job!=activeImport||job.cancelled||isFinishing()||isDestroyed())return false;
        activeImport=null;importing=false;importHidden=false;importCanHide=false;importSnapshot=null;
        if(importPanel!=null){importPanel.dismiss();importPanel=null;}
        refreshHeader();return true;
    }
    private void cancelImport(MusicFolderImport.Job job){
        if(job!=activeImport)return;
        boolean wasScan=importCanHide;job.cancel();activeImport=null;importing=false;
        importHidden=false;importCanHide=false;importSnapshot=null;
        if(importPanel!=null){importPanel.dismiss();importPanel=null;}
        if(!isFinishing()&&!isDestroyed()){
            refreshHeader();if(wasScan)message("Import cancelled. No new tracks added.");
        }
    }
    private void closeImporter(){
        if(activeImport!=null){activeImport.cancel();activeImport=null;}
        if(importPanel!=null){importPanel.dismiss();importPanel=null;}
        importing=false;importCanHide=false;importHidden=false;importSnapshot=null;importIo.shutdownNow();
    }
    private void finishImportFailure(MusicFolderImport.Job job,String error){
        boolean hidden=importHidden&&job==activeImport;
        if(!endImport(job))return;
        if(hidden){
            backgroundImportError=error;refreshHeader();message("Music import could not finish. Tap Import issue for details.");
        }else storageProblem(error);
    }
    private void startImport(MusicFolderImport.Discovery discovery){
        MusicFolderImport.Job job=beginImport("Preparing music import",true);if(job==null)return;
        ArrayList<Uri> existing=new ArrayList<>();for(Track t:player.tracks)existing.add(t.getUri());
        importIo.execute(()->{
            try{
                MusicFolderImport.Result result=importer().run(job,existing,discovery,snapshot->handler.post(()->{
                    if(activeImport==job&&importPanel!=null){
                        importSnapshot=snapshot;importPanel.update(snapshot);updateImportIndicator();
                    }
                }));
                job.check();handler.post(()->{
                    if(activeImport!=job||job.cancelled||isFinishing()||isDestroyed())return;
                    if(player==null){finishImportFailure(job,"Library disconnected; try again.");return;}
                    boolean hidden=importHidden;
                    int before=player.tracks.size();player.addTracks(result.tracks);
                    int added=player.tracks.size()-before;
                    if(!endImport(job))return;
                    if(hidden){
                        // Do not force-navigation or a blocking result dialog for a hidden import.
                        backgroundResult=result;backgroundAdded=added;refreshHeader();
                        message(added>0?added+" tracks imported.":"Import finished. Tap Import done for details.");
                    }else{
                        if(added>0)setTab("Library");
                        showImportResult(result,added);
                    }
                });
            }catch(java.util.concurrent.CancellationException|android.os.OperationCanceledException ignored){}
            catch(Exception e){handler.post(()->finishImportFailure(job,"The import could not finish. No new tracks added."));}
        });
    }
    private void showImportResult(MusicFolderImport.Result result,int added){
        String status=added>0?added+" new track"+(added==1?"":"s")+" added to your library.":result.found>0?"No new tracks were added.":"No audio files were found.";
        String detail=status+"\n\nFolders scanned: "+result.folders+"\nAudio files found: "+result.found+"\nAlready in library / duplicates: "+result.duplicates+"\nUnreadable files or folders: "+result.errors;
        if(result.metadataPending>0&&added>0)detail+="\n\nMusic is ready to play. Song details and album / artist tags will update in the background.";
        if(!result.reason.isEmpty())detail+="\n"+result.reason;
        if(result.errors>0)detail+="\n\nCheck that the SD card is mounted and the app has music permission.";
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle(added>0?"Import complete":"Import finished")
                .setMessage(detail).setPositiveButton("Done",null);
        if(added==0&&result.duplicates==0)b.setNeutralButton("Browse folders",(d,w)->accessDeviceStorage());
        b.show();
    }

    // Animated folder / music graphic and real scan counters, matching the current color palette.
    private final class ImportPanel {
        final Dialog dialog;
        final TextView phase,current,percentage,folders,found,added,skipped;
        final ProgressBar bar;
        final ScanGraphic graphic;
        ImportPanel(MusicFolderImport.Job job,String initial,boolean canHide){
            dialog=new Dialog(MainActivity.this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout panel=column();panel.setPadding(dp(22),dp(21),dp(22),dp(18));
            panel.setBackground(bordered(PANEL,24,LINE));

            graphic=new ScanGraphic();boolean shortScreen=getResources().getDisplayMetrics().heightPixels<dp(540);LinearLayout.LayoutParams art=lp(shortScreen?74:114,shortScreen?74:114);art.gravity=Gravity.CENTER_HORIZONTAL;panel.addView(graphic,art);
            space(panel,10);
            TextView title=text("Music import",23,TEXT,true);title.setGravity(Gravity.CENTER);panel.addView(title,lp(-1,-2));
            space(panel,5);phase=text(initial,14,SOFT,true);phase.setGravity(Gravity.CENTER);panel.addView(phase,lp(-1,-2));
            space(panel,10);current=text("Checking storage…",12,MUTED,false);current.setGravity(Gravity.CENTER);current.setSingleLine(true);current.setEllipsize(TextUtils.TruncateAt.MIDDLE);panel.addView(current,lp(-1,-2));
            space(panel,16);
            bar=new ProgressBar(MainActivity.this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setIndeterminate(true);bar.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(SOFT));
            bar.setProgressTintList(android.content.res.ColorStateList.valueOf(SOFT));bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(LINE));
            bar.setMax(100);panel.addView(bar,lp(-1,7));
            space(panel,7);percentage=text("Discovering files…",11,MUTED,true);percentage.setGravity(Gravity.CENTER);panel.addView(percentage,lp(-1,-2));
            space(panel,15);
            LinearLayout stats1=row();folders=metric(stats1,"Folders");gap(stats1,8);found=metric(stats1,"Audio found");panel.addView(stats1,lp(-1,-2));
            space(panel,8);
            LinearLayout stats2=row();added=metric(stats2,"Ready to add");gap(stats2,8);skipped=metric(stats2,"Skipped");panel.addView(stats2,lp(-1,-2));
            space(panel,17);
            TextView cancel=text("Cancel import",14,SOFT,true);cancel.setGravity(Gravity.CENTER);
            cancel.setBackground(bordered(CARD,13,LINE));cancel.setPadding(dp(12),dp(12),dp(12),dp(12));
            click(cancel,()->cancelImport(job),"Cancel import");
            if(canHide){
                LinearLayout actions=row();actions.addView(cancel,weight(1,48));gap(actions,8);
                TextView hide=text("Hide",14,ON_ACCENT,true);hide.setGravity(Gravity.CENTER);
                hide.setBackground(solidBorder(LAV,13,LINE));
                click(hide,()->hideImport(job),"Hide import and continue in background");
                actions.addView(hide,weight(1,48));panel.addView(actions,lp(-1,-2));
            }else panel.addView(cancel,lp(-1,48));
            ScrollView panelScroll=new ScrollView(MainActivity.this);
            panelScroll.setFillViewport(false);panelScroll.setVerticalScrollBarEnabled(false);
            panelScroll.addView(panel,new ScrollView.LayoutParams(-1,-2));
            dialog.setContentView(panelScroll);dialog.setCanceledOnTouchOutside(false);
            dialog.setOnCancelListener(d->{if(canHide)hideImport(job);else cancelImport(job);});
        }
        TextView metric(LinearLayout group,String label){
            LinearLayout cell=column();cell.setGravity(Gravity.CENTER);cell.setPadding(dp(6),dp(10),dp(6),dp(10));
            cell.setBackground(bordered(CARD,12,LINE));TextView number=text("0",20,TEXT,true);number.setGravity(Gravity.CENTER);
            cell.addView(number,lp(-1,-2));space(cell,4);TextView caption=text(label,11,MUTED,false);caption.setGravity(Gravity.CENTER);cell.addView(caption,lp(-1,-2));
            group.addView(cell,weight(1,-2));return number;
        }
        void show(){
            if(dialog.isShowing())return;
            dialog.show();
            if(importSnapshot!=null)update(importSnapshot);
            graphic.invalidate();
            Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                window.setLayout(Math.max(dp(180),Math.min(getResources().getDisplayMetrics().widthPixels-dp(24),dp(360))),getResources().getDisplayMetrics().heightPixels<dp(520)?Math.max(dp(180),getResources().getDisplayMetrics().heightPixels-dp(70)):-2);}
        }
        void update(MusicFolderImport.Snapshot s){
            phase.setText(s.phase);current.setText(s.current);
            folders.setText(String.valueOf(s.folders));found.setText(String.valueOf(s.found));added.setText(String.valueOf(s.added));skipped.setText(String.valueOf(s.duplicates+s.errors));
            if(s.determinate){
                int percent=s.found<=0?100:(int)Math.min(100,(long)s.processed*100/s.found);
                if(bar.isIndeterminate())bar.setIndeterminate(false);bar.setProgress(percent);
                percentage.setText(s.processed+" / "+s.found+" files checked · "+percent+"%");graphic.progress=percent/100f;
            }else{if(!bar.isIndeterminate())bar.setIndeterminate(true);percentage.setText("Discovering files…");graphic.progress=-1;}
            graphic.invalidate();
        }
        void dismiss(){if(dialog.isShowing())dialog.dismiss();}
    }
    private final class ScanGraphic extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        float progress=-1;
        ScanGraphic(){super(MainActivity.this);setContentDescription("Folder scanning animation");}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);float size=Math.min(getWidth(),getHeight());
            canvas.save();canvas.translate((getWidth()-size)/2,(getHeight()-size)/2);canvas.scale(size/120f,size/120f);
            paint.setStyle(Paint.Style.FILL);paint.setColor(CARD);canvas.drawCircle(60,60,48,paint);
            paint.setColor(LINE);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2.5f);
            canvas.drawCircle(60,60,53,paint);paint.setColor(SOFT);paint.setStrokeWidth(4.2f);paint.setStrokeCap(Paint.Cap.ROUND);
            float start=(SystemClock.uptimeMillis()%1600)/1600f*360-90;
            canvas.drawArc(new RectF(7,7,113,113),progress<0?start:-90,progress<0?86:360*progress,false,paint);
            paint.setColor(LAV);paint.setStyle(Paint.Style.FILL);canvas.drawCircle(60,60,36,paint);
            paint.setColor(ON_ACCENT);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(3);paint.setStrokeJoin(Paint.Join.ROUND);
            Path folder=new Path();folder.moveTo(35,48);folder.lineTo(49,48);folder.lineTo(55,54);folder.lineTo(84,54);folder.lineTo(84,78);folder.lineTo(35,78);folder.close();canvas.drawPath(folder,paint);
            paint.setStyle(Paint.Style.FILL);canvas.drawOval(new RectF(50,66,60,74),paint);canvas.drawOval(new RectF(65,62,75,70),paint);
            paint.setStyle(Paint.Style.STROKE);canvas.drawLine(59,69,59,56,paint);canvas.drawLine(74,65,74,52,paint);canvas.drawLine(59,57,74,52,paint);
            canvas.restore();if(progress<0&&isShown())postInvalidateDelayed(32);
        }
    }

    private void requestArtwork(){Track t=current();if(t==null){artRequested="";return;}if(t.uri.equals(artRequested)||t.uri.equals(player.artUri()))return;final String uri=t.uri;artRequested=uri;io.execute(()->{Bitmap bitmap=null;MediaMetadataRetriever m=new MediaMetadataRetriever();try{m.setDataSource(this,Uri.parse(uri));byte[] bytes=m.getEmbeddedPicture();if(bytes!=null&&bytes.length>0){BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);int sample=1;while(o.outWidth/sample>900||o.outHeight/sample>900)sample*=2;o.inJustDecodeBounds=false;o.inSampleSize=sample;bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);}}catch(Exception ignored){}finally{try{m.release();}catch(Exception ignored){}}Bitmap art=bitmap;runOnUiThread(()->{if(!isFinishing()&&player!=null)player.setArtwork(uri,art);});});}

    private class Art extends View {
        final Track track;Bitmap image;final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        Art(Track t,Bitmap b){super(MainActivity.this);track=t;image=b;}
        void setImage(Bitmap bitmap){image=bitmap;invalidate();}
        @Override protected void onDraw(Canvas c){float w=getWidth(),h=getHeight(),d=Math.min(w,h),r=d*.09f;RectF box=new RectF(0,0,w,h);Path clip=new Path();clip.addRoundRect(box,r,r,Path.Direction.CW);c.save();c.clipPath(clip);
            if(image!=null&&!image.isRecycled()){float s=Math.max(w/image.getWidth(),h/image.getHeight()),iw=image.getWidth()*s,ih=image.getHeight()*s;paint.setShader(null);c.drawBitmap(image,null,new RectF((w-iw)/2,(h-ih)/2,(w+iw)/2,(h+ih)/2),paint);}
            else{int variant=track==null?0:Math.abs(track.title.hashCode()%4);int[] a=customPalette?new int[]{SOFT,LAV,PANEL}:variant==1?new int[]{0xffc8c6d0,0xff777887,0xff3e3d45}:variant==2?new int[]{0xffb8b1c5,0xff81788f,0xff48434f}:variant==3?new int[]{0xffaaa8b1,0xff64636d,0xff323137}:new int[]{0xffb8b3c6,LAV,0xff3b3844};paint.setShader(new LinearGradient(0,0,w,h,a,null,Shader.TileMode.CLAMP));c.drawRect(box,paint);float cx=w*.5f,cy=h*.5f,rad=d*.395f;paint.setShader(new SweepGradient(cx,cy,customPalette?new int[]{PANEL,SOFT,CARD,LAV,PANEL}:new int[]{0xff37343e,0xffb7b0c8,0xff413d4a,0xff898397,0xff37343e},null));c.drawCircle(cx,cy,rad,paint);paint.setShader(null);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(Math.max(.45f,d*.004f));paint.setColor(0x47e6e1f0);for(int i=1;i<=15;i++)c.drawCircle(cx,cy,rad*i/16f,paint);paint.setStyle(Paint.Style.FILL);paint.setShader(new RadialGradient(cx,cy,rad*.36f,customPalette?new int[]{SOFT,LAV,PANEL}:new int[]{0xffd2cce0,0xff777086,0xff514b5c},null,Shader.TileMode.CLAMP));c.drawCircle(cx,cy,rad*.36f,paint);paint.setShader(null);paint.setColor(customPalette?BG:0xff302d38);c.drawCircle(cx,cy,rad*.075f,paint);}
            c.restore();
        }
    }
    private class Glyph extends View {
        final String name;final int color;final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);Glyph(String n,int col){super(MainActivity.this);name=n;color=col;}
        void line(Canvas c,float... xy){Path a=new Path();a.moveTo(xy[0],xy[1]);for(int i=2;i<xy.length;i+=2)a.lineTo(xy[i],xy[i+1]);c.drawPath(a,p);}
        @Override protected void onDraw(Canvas canvas){float size=Math.min(getWidth(),getHeight());canvas.save();canvas.translate((getWidth()-size)/2,(getHeight()-size)/2);canvas.scale(size/24,size/24);p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.8f);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
            switch(name){case "wave":line(canvas,3,10,3,14);line(canvas,7,7,7,17);line(canvas,12,3,12,21);line(canvas,17,7,17,17);line(canvas,21,10,21,14);break;
                case "home":line(canvas,3,10,12,3,21,10,21,21,3,21,3,10);line(canvas,9,21,9,13,15,13,15,21);break;
                case "disc":canvas.drawCircle(12,12,9,p);canvas.drawCircle(12,12,2,p);canvas.drawArc(new RectF(5,5,19,19),190,85,false,p);canvas.drawArc(new RectF(5,5,19,19),10,85,false,p);break;
                case "music":line(canvas,9,18,9,5,21,3,21,16);line(canvas,9,9,21,7);canvas.drawOval(new RectF(3,15,9,20),p);canvas.drawOval(new RectF(15,13,21,18),p);break;
                case "heartFill":p.setStyle(Paint.Style.FILL);
                case "heart":Path heart=new Path();heart.moveTo(12,21);heart.cubicTo(8,17,2,13,2,8);heart.cubicTo(2,2,9,1,12,7);heart.cubicTo(15,1,22,2,22,8);heart.cubicTo(22,13,16,17,12,21);canvas.drawPath(heart,p);break;
                case "queue":line(canvas,4,5,20,5);line(canvas,4,11,20,11);line(canvas,4,17,15,17);canvas.drawCircle(19,17,1,p);break;
                case "eq":line(canvas,5,3,5,21);line(canvas,12,3,12,21);line(canvas,19,3,19,21);p.setStrokeWidth(2.5f);line(canvas,2,8,8,8);line(canvas,9,15,15,15);line(canvas,16,10,22,10);break;
                case "plus":line(canvas,12,5,12,19);line(canvas,5,12,19,12);break;
                case "settings":
                    Path gear=new Path();
                    for(int i=0;i<32;i++){
                        double angle=-Math.PI/2+i*Math.PI/16;
                        float radius= (((i % 4) == 0) || ((i % 4) == 3)) ? 10f : 8f;
                        float x=12+(float)Math.cos(angle)*radius,y=12+(float)Math.sin(angle)*radius;
                        if(i==0)gear.moveTo(x,y);else gear.lineTo(x,y);
                    }
                    gear.close();canvas.drawPath(gear,p);canvas.drawCircle(12,12,3.2f,p);break;
                case "timer":canvas.drawCircle(12,13,8,p);line(canvas,9,2,15,2);line(canvas,12,5,12,2);line(canvas,12,8,12,13,15,15);break;
                case "screen":canvas.drawRoundRect(4,3,20,21,2,2,p);line(canvas,9,18,15,18);break;
                case "person":canvas.drawCircle(12,7,4,p);canvas.drawArc(new RectF(3,13,21,27),180,180,false,p);break;
                case "people":canvas.drawCircle(9,7,3.5f,p);canvas.drawArc(new RectF(2,12,16,24),180,180,false,p);canvas.drawArc(new RectF(13,4,22,12),-90,180,false,p);canvas.drawArc(new RectF(13,13,24,24),190,160,false,p);break;
                case "tag":line(canvas,3,3,12,3,21,12,12,21,3,12,3,3);canvas.drawCircle(7,7,1.5f,p);break;
                case "glass":
                    canvas.drawRoundRect(3,3,21,21,5,5,p);
                    line(canvas,6,12,12,6);line(canvas,6,17,17,6);line(canvas,12,18,18,12);
                    break;
                case "more":
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(5,12,1.7f,p);canvas.drawCircle(12,12,1.7f,p);canvas.drawCircle(19,12,1.7f,p);break;
                case "folder":line(canvas,3,6,9,6,12,9,21,9,21,20,3,20,3,6);break;
                case "trash":line(canvas,4,6,20,6);line(canvas,9,6,9,3,15,3,15,6);line(canvas,6,6,7,21,17,21,18,6);line(canvas,10,10,10,17);line(canvas,14,10,14,17);break;
                case "palette":canvas.drawCircle(12,12,9,p);canvas.drawCircle(8,8,1.2f,p);canvas.drawCircle(14,7,1.2f,p);canvas.drawCircle(17,12,1.2f,p);canvas.drawCircle(8,15,1.2f,p);break;
                case "info":canvas.drawCircle(12,12,9,p);line(canvas,12,11,12,17);canvas.drawCircle(12,7,0.7f,p);break;
                case "search":canvas.drawCircle(10.5f,10.5f,6.6f,p);line(canvas,16,16,21,21);break;
                case "play":p.setStyle(Paint.Style.FILL);Path play=new Path();play.moveTo(7,4);play.lineTo(21,12);play.lineTo(7,20);play.close();canvas.drawPath(play,p);break;
                case "pause":p.setStyle(Paint.Style.FILL);canvas.drawRoundRect(6,4,10,20,1,1,p);canvas.drawRoundRect(14,4,18,20,1,1,p);break;
                case "next":case "prev":boolean reversed=name.equals("prev");if(reversed){canvas.translate(24,0);canvas.scale(-1,1);}p.setStyle(Paint.Style.FILL);Path skip=new Path();skip.moveTo(4,4);skip.lineTo(17,12);skip.lineTo(4,20);skip.close();canvas.drawPath(skip,p);canvas.drawRoundRect(18,4,20,20,.5f,.5f,p);break;
                case "shuffle":line(canvas,3,6,6,6,18,18,21,18);line(canvas,17,14,21,18,17,22);line(canvas,3,18,6,18,18,6,21,6);line(canvas,17,2,21,6,17,10);break;
                case "repeat":line(canvas,20,7,5,7,3,9,3,12);line(canvas,17,4,20,7,17,10);line(canvas,4,17,19,17,21,15,21,12);line(canvas,7,14,4,17,7,20);break;
                case "volume":line(canvas,3,9,7,9,12,5,12,19,7,15,3,15,3,9);canvas.drawArc(new RectF(11,7,19,17),-55,110,false,p);canvas.drawArc(new RectF(10,3,23,21),-55,110,false,p);break;
                case "back":line(canvas,14,5,7,12,14,19);line(canvas,7,12,21,12);break;
                case "chevron":line(canvas,9,5,16,12,9,19);break;
            }
            canvas.restore();
        }
    }
}


