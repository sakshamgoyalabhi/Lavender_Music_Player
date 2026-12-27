package com.saksham.haze;
import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.*;
import android.media.session.*;
import android.os.*;
import android.util.Log;
import org.json.*;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;

public class PlaybackService extends Service {
    public static final String ACTION_PLAY="haze.PLAY",ACTION_PAUSE="haze.PAUSE",ACTION_NEXT="haze.NEXT",ACTION_PREV="haze.PREV",ACTION_STOP="haze.STOP";
    private static final String CHANNEL="haze_playback"; private static final int NOTIFICATION=42;
    public final ArrayList<Track> tracks=new ArrayList<>();
    private final LinkedHashMap<String,ArrayList<String>> playlists=new LinkedHashMap<>();
    private final ArrayList<String> recentPlayed=new ArrayList<>();
    private final ArrayList<String> scopedQueue=new ArrayList<>();
    private String queueName="Library";
    private final ExecutorService tagExecutor=Executors.newSingleThreadExecutor();
    private final Handler tagsHandler=new Handler(Looper.getMainLooper());
    private boolean scanningTags=false;
    private int tagScanTotal=0, tagScanDone=0;
    private long lastTagRefresh=0, lastTagSave=0;
    public int index=-1; public boolean shuffle=false,repeat=false,ready=false,preparing=false;
    public boolean hiFiMode=true, usbSourceRate=true, bitPerfectMode=false;
    // 0 = Android system player, 1 = auto-detect, 2 = PCM AudioTrack driver.
    public int driverMode=1, upsampleFactor=1, preferredPcmEncoding=0;
    private PcmDriver pcm;
    public final boolean hiByDevice=SoundDsp.isHiBy();
    private SoundDsp.Config sound=new SoundDsp.Config();
    private android.media.audiofx.Equalizer nativeEq;
    private float nativeEqHeadroom=1;
    private boolean nativeEqActive=false;
    public SoundDsp.Config soundSettings(){return sound.copy();}
    public boolean updateSound(SoundDsp.Config next){
        if(next==null||bitPerfectMode&&next.enabled())return false;
        next=next.copy();next.sanitize(hiByDevice,bitPerfectMode);
        boolean backendChanged=sound.enabled()!=next.enabled();
        boolean toggleChanged=!java.util.Arrays.equals(sound.on,next.on)||sound.extraActive()!=next.extraActive();
        sound=next;sound.save(prefs);
        if(backendChanged){reconfigureAudio();return true;}
        if(pcm!=null)pcm.setSound(next);
        if(media!=null&&ready){applyNativeEq();applyVolume();}
        if(toggleChanged)notifyChanges();
        return true;
    }
    public String soundStatus(){
        if(bitPerfectMode)return "Bypassed · bit-perfect mode";
        if(!sound.enabled())return "Off";
        if(pcm!=null&&ready)return "Active · Lavender PCM DSP";
        if(preparing)return "Preparing audio effects…";
        if(media!=null&&ready){
            String status=nativeEqActive?"Android session EQ active":sound.on[SoundDsp.EQ]?"Android session EQ unavailable":"No EQ enabled";
            return (sound.on[SoundDsp.PEQ]||sound.on[SoundDsp.TONE]||sound.extraActive())?status+"; extra effects unavailable on fallback":status;
        }
        return "Enabled · applies on playback";
    }
    private void releaseNativeEq(){
        if(nativeEq!=null){try{nativeEq.release();}catch(Exception ignored){}nativeEq=null;}
        nativeEqHeadroom=1;nativeEqActive=false;
    }
    private void applyNativeEq(){
        if(media==null||bitPerfectMode||!sound.on[SoundDsp.EQ]){releaseNativeEq();return;}
        try{
            if(nativeEq==null)nativeEq=new android.media.audiofx.Equalizer(0,media.getAudioSessionId());
            short[] range=nativeEq.getBandLevelRange();double boost=0;
            for(short band=0;band<nativeEq.getNumberOfBands();band++){
                double hz=nativeEq.getCenterFreq(band)/1000.0;
                short level=(short)Math.max(range[0],Math.min(range[1],Math.round(sound.graphicGain(hz)*100)));
                nativeEq.setBandLevel(band,level);boost=Math.max(boost,level/100.0);
            }
            nativeEqActive=nativeEq.setEnabled(true)==android.media.audiofx.AudioEffect.SUCCESS&&nativeEq.getEnabled();
            if(!nativeEqActive){releaseNativeEq();return;}
            nativeEqHeadroom=(float)Math.pow(10,(sound.preamp-boost)/20);
        }catch(Exception ignored){releaseNativeEq();}
    }
    private int pendingPosition=0;
    private String driverStatus="Waiting for playback";
    private int lastPcmRouteId=-1;
    private long lastRouteRestart=0;
    public float volume=0.8f;
    private boolean playOnReady=false,focusHeld=false,ducked=false,foreground=false,notificationVisible=false,resumeOnGain=false;
    private MediaPlayer media; private MediaSession session; private AudioManager manager;
    private AudioFocusRequest focusRequest; private final ArrayList<Runnable> listeners=new ArrayList<>();
    private android.content.SharedPreferences prefs;
    private final IBinder binder=new LocalBinder(); private final Random random=new Random(); private String error=null;
    private Bitmap artwork; private String artFor="";
    private final AudioAttributes musicAttributes=new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build();
    private final Handler audioHandler=new Handler(Looper.getMainLooper());
    private final ExecutorService audioInfoExecutor=Executors.newSingleThreadExecutor();
    private Future<?> audioInfoJob;
    private String infoUri="";
    private AudioInfo sourceInfo=new AudioInfo();
    private boolean infoLoading=false,destroyed=false;
    private AudioDeviceInfo mixerDevice;
    private String mixerAttempt="",mixerStatus="Not requested";
    private String routedOutput="Not playing";
    public class LocalBinder extends Binder {public PlaybackService getService(){return PlaybackService.this;}}
    @Override public IBinder onBind(Intent i){return binder;}
    @Override public void onCreate(){
        super.onCreate();prefs=getSharedPreferences("haze_music",MODE_PRIVATE);restore();
        manager=(AudioManager)getSystemService(AUDIO_SERVICE);
        AudioAttributes attrs=musicAttributes;
        focusRequest=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).setOnAudioFocusChangeListener(this::onFocus).build();
        NotificationManager nm=getSystemService(NotificationManager.class);nm.createNotificationChannel(new NotificationChannel(CHANNEL,"Music playback",NotificationManager.IMPORTANCE_LOW));
        session=new MediaSession(this,"Haze");session.setCallback(new MediaSession.Callback(){
            @Override public void onPlay(){play();}
            @Override public void onPause(){pause();}
            @Override public void onSkipToNext(){next(false);}
            @Override public void onSkipToPrevious(){previous();}
            @Override public void onSeekTo(long p){seek((int)p);}
            @Override public void onStop(){stopPlayback();}
        });session.setActive(true);requestSourceInfo();updateSession();refreshLibraryTags(false);
        IntentFilter f=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(noisy,f,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(noisy,f);
    }
    private final BroadcastReceiver noisy=new BroadcastReceiver(){@Override public void onReceive(Context c,Intent i){if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(i.getAction()))pause();}};
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i!=null){String a=i.getAction();if(ACTION_PLAY.equals(a))play();else if(ACTION_PAUSE.equals(a))pause();else if(ACTION_NEXT.equals(a))next(false);else if(ACTION_PREV.equals(a))previous();else if(ACTION_STOP.equals(a))stopPlayback();}
        return START_NOT_STICKY;
    }
    private void restore(){
        try{JSONArray arr=new JSONArray(prefs.getString("tracks","[]"));for(int i=0;i<arr.length();i++){Track t=Track.from(arr.getJSONObject(i));if(!t.uri.isEmpty())tracks.add(t);}}catch(Exception ignored){}
        restoreCollections();
        index=prefs.getInt("index",-1);if(index<0||index>=tracks.size())index=tracks.isEmpty()?-1:0;
        if(!scopedQueue.isEmpty()&&(current()==null||!scopedQueue.contains(current().uri))){scopedQueue.clear();queueName="Library";}
        driverMode=Math.max(0,Math.min(2,prefs.getInt("driverMode_v2",1)));
        hiFiMode=driverMode!=0;usbSourceRate=prefs.getBoolean("usbSourceRate",true);
        bitPerfectMode=prefs.getBoolean("bitPerfect_v2",false);
        preferredPcmEncoding=prefs.getInt("pcmEncoding_v2",0);
        if(preferredPcmEncoding!=0&&pcmBits(preferredPcmEncoding)==0)preferredPcmEncoding=0;
        upsampleFactor=prefs.getInt("upsample_v2",1);
        if(upsampleFactor!=2&&upsampleFactor!=4)upsampleFactor=1;
        if(bitPerfectMode){upsampleFactor=1;preferredPcmEncoding=0;}
        shuffle=prefs.getBoolean("shuffle",false);repeat=prefs.getBoolean("repeat",false);volume=prefs.getFloat("volume",0.8f);
        sound=SoundDsp.Config.load(prefs,hiByDevice,bitPerfectMode);
    }
    public void save(){JSONArray arr=new JSONArray();for(Track t:tracks)arr.put(t.json());android.content.SharedPreferences.Editor e=prefs.edit().putString("tracks",arr.toString()).putInt("index",index).putBoolean("shuffle",shuffle).putBoolean("repeat",repeat).putFloat("volume",volume).putBoolean("hiFi",hiFiMode).putBoolean("usbSourceRate",usbSourceRate).putInt("driverMode_v2",driverMode).putBoolean("bitPerfect_v2",bitPerfectMode).putInt("upsample_v2",upsampleFactor).putInt("pcmEncoding_v2",preferredPcmEncoding)
            .putString("playlists_v1",playlistJson().toString())
            .putString("recent_v1",uriJson(recentPlayed).toString())
            .putString("queue_v1",uriJson(scopedQueue).toString()).putString("queue_name",queueName);e.apply();}
    public Track current(){return index>=0&&index<tracks.size()?tracks.get(index):null;}
    public boolean isPlaying(){try{return ready&&(pcm!=null?pcm.isPlaying():media!=null&&media.isPlaying());}catch(Exception e){return false;}}
    public int position(){try{return ready&&pcm!=null?pcm.position():ready&&media!=null?media.getCurrentPosition():pendingPosition;}catch(Exception e){return pendingPosition;}}
    public int duration(){try{return ready&&pcm!=null&&pcm.duration()>0?pcm.duration():ready&&media!=null?media.getDuration():(current()==null?0:(int)Math.min(Integer.MAX_VALUE,current().duration));}catch(Exception e){return 0;}}
    public Bitmap art(){return artwork;}
    public String artUri(){return artFor;}
    public void setArtwork(String uri,Bitmap b){if(current()!=null&&current().uri.equals(uri)){artFor=uri;artwork=b;notifyChanges();updateNotification();}}
    public String takeError(){String e=error;error=null;return e;}
    public void addListener(Runnable r){if(!listeners.contains(r))listeners.add(r);}
    public void removeListener(Runnable r){listeners.remove(r);}
    private void notifyChanges(){requestSourceInfo();updateSession();for(Runnable r:new ArrayList<>(listeners))r.run();}
    public void addTracks(List<Track> additions){
        HashSet<String> existing=new HashSet<>();for(Track t:tracks)existing.add(t.uri);
        for(Track t:additions)if(existing.add(t.uri))tracks.add(t);if(index<0&&!tracks.isEmpty())index=0;save();refreshLibraryTags(false);notifyChanges();
    }
    public void favorite(String uri){for(Track t:tracks)if(t.uri.equals(uri)){t.favorite=!t.favorite;break;}save();notifyChanges();}
    public void remove(String uri){
        int n=indexOf(uri);if(n<0)return;
        boolean selected=n==index,wasPlaying=isPlaying();
        ArrayList<Track> oldQueue=queueTracks();int qindex=queueIndex(oldQueue,uri);
        tracks.remove(n);recentPlayed.remove(uri);scopedQueue.remove(uri);
        for(ArrayList<String> list:playlists.values())list.remove(uri);
        if(scopedQueue.isEmpty())queueName="Library";
        if(selected){
            releasePlayer();pendingPosition=0;artwork=null;artFor="";
            ArrayList<Track> queue=queueTracks();
            index=queue.isEmpty()?-1:indexOf(queue.get(Math.min(Math.max(0,qindex),queue.size()-1)).uri);
            if(index>=0&&wasPlaying)prepare(true);else endForeground();
        }else if(n<index)index--;
        save();notifyChanges();
    }
    public void clear(){
        stopPlayback();tracks.clear();recentPlayed.clear();scopedQueue.clear();queueName="Library";
        for(ArrayList<String> list:playlists.values())list.clear();
        index=-1;artwork=null;artFor="";save();notifyChanges();
    }
    public void select(String uri,boolean start){int n=-1;for(int i=0;i<tracks.size();i++)if(tracks.get(i).uri.equals(uri)){n=i;break;}if(n<0)return;if(index==n&&(media!=null||pcm!=null||ready||preparing)){if(start){if(isPlaying())pause();else play();}return;}index=n;artwork=null;artFor="";save();prepare(start);}
    public void play(){
        if(current()==null)return;
        if(preparing){playOnReady=true;return;}
        if((media==null&&pcm==null)||!ready){prepareAt(true,pendingPosition,false,null);return;}
        startReady();
    }
    private void prepare(boolean start){prepareAt(start,0,false,null);}
    private void prepareAt(boolean start,int at,boolean forceAndroid,String fallbackReason){
        releasePlayer();Track track=current();
        pendingPosition=Math.max(0,at);
        if(track==null){pendingPosition=0;notifyChanges();return;}
        // No PCM or USB mixer resources should remain allocated for a paused selection.
        if(!start){ready=true;preparing=false;playOnReady=false;driverStatus="Paused · driver will be selected on play";notifyChanges();return;}
        preparing=true;playOnReady=start;lastPcmRouteId=-1;
        if(!forceAndroid&&(driverMode!=0||sound.enabled())){
            driverStatus="Checking PCM driver…";
            PcmDriver candidate=new PcmDriver(this,track.getUri(),manager,musicAttributes,audioHandler,
                    new PcmDriver.Listener(){
                        @Override public void ready(PcmDriver d){
                            if(pcm!=d||destroyed)return;
                            preparing=false;ready=true;driverStatus=sound.enabled()?"PCM AudioTrack · sound DSP":"Hi-Res PCM · AudioTrack";
                            if(d.duration()>0)track.duration=d.duration();
                            applyVolume();save();if(playOnReady)startReady();else notifyChanges();
                        }
                        @Override public void completed(PcmDriver d){
                            if(pcm!=d||destroyed)return;
                            next(true);
                        }
                        @Override public void fallback(PcmDriver d,String reason){
                            if(pcm!=d||destroyed)return;
                            int pos=ready?d.position():pendingPosition;
                            boolean resume=playOnReady||isPlaying();
                            prepareAt(resume,pos,true,reason);
                        }
                        @Override public void routeChanged(PcmDriver d){
                            if(pcm!=d||destroyed)return;
                            AudioDeviceInfo route=d.route();
                            int id=route==null?-1:route.getId();
                            boolean changed=lastPcmRouteId>=0&&id>=0&&id!=lastPcmRouteId;
                            boolean bitMismatch=d.bitPerfectRequestedToMixer()&&!d.isBitPerfectActive()&&id>=0;
                            lastPcmRouteId=id;updateOutputPreference();
                            long now=SystemClock.elapsedRealtime();
                            if(bitMismatch&&isPlaying()){
                                prepareAt(true,position(),true,"USB route no longer matches bit-perfect preference");return;
                            }
                            if(changed&&isPlaying()&&now-lastRouteRestart>1800){
                                lastRouteRestart=now;
                                prepareAt(true,position(),false,null);return;
                            }
                            notifyChanges();
                        }
                    },sound.enabled()?2:driverMode,usbSourceRate,bitPerfectMode,upsampleFactor,preferredPcmEncoding,pendingPosition,volume,sound);
            pcm=candidate;candidate.prepare();notifyChanges();return;
        }
        driverStatus=fallbackReason==null?"Android system · MediaPlayer":
                fallbackReason.startsWith("Auto:")?"Android system · "+fallbackReason.substring(6):"Android fallback · "+fallbackReason;
        try{
            MediaPlayer p=new MediaPlayer();media=p;p.setAudioAttributes(musicAttributes);
            if(Build.VERSION.SDK_INT>=28)p.addOnRoutingChangedListener(router->{
                if(media==p&&isPlaying()){
                    updateOutputPreference();
                    notifyChanges();
                }
            },audioHandler);
            p.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK);
            p.setDataSource(this,track.getUri());
            p.setOnPreparedListener(mp->{if(media!=mp)return;preparing=false;ready=true;try{
                track.duration=mp.getDuration();if(pendingPosition>0)mp.seekTo(Math.min(pendingPosition,mp.getDuration()));
                applyNativeEq();
                applyVolume();save();if(playOnReady)startReady();else notifyChanges();
            }catch(Exception e){fail("Could not prepare this file.");}});
            p.setOnCompletionListener(mp->{if(media==mp)next(true);});
            p.setOnErrorListener((mp,what,extra)->{if(media==mp)fail("This audio file is unavailable or unsupported.");return true;});
            p.prepareAsync();notifyChanges();
        }catch(Exception e){fail("Could not open this audio file. Try importing it again.");}
    }
    private boolean requestFocus(){if(focusHeld)return true;try{focusHeld=manager.requestAudioFocus(focusRequest)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;return focusHeld;}catch(Exception e){return false;}}
    private void startReady(){
        if((media==null&&pcm==null)||!ready)return;
        // A media foreground service keeps playback active when the Activity is backgrounded.
        try{
            startForeground(NOTIFICATION,notification());
            foreground=true;notificationVisible=true;
        }catch(Exception e){Log.w("Haze","Foreground notification unavailable",e);}
        if(!requestFocus()){
            if(pcm!=null){int pos=position();releasePlayer();pendingPosition=pos;ready=current()!=null;}
            error="Audio is currently in use by another app.";endForeground();notifyChanges();return;
        }
        try{applyVolume();if(pcm!=null)pcm.start();else media.start();resumeOnGain=false;rememberPlayed();
            updateOutputPreference();notifyChanges();updateNotification();
            final MediaPlayer started=media;
            final PcmDriver startedPcm=pcm;
            audioHandler.postDelayed(()->{if(media==started&&pcm==startedPcm&&isPlaying()){updateOutputPreference();notifyChanges();}},500);
        }catch(Exception e){fail("Playback could not start.");}
    }
    public void pause(){pauseInternal(false);}
    private void pauseInternal(boolean transientLoss){
        playOnReady=false;resumeOnGain=transientLoss&&isPlaying();
        if(pcm!=null){
            // Free the USB preference and PCM output while paused. Resume at the saved position.
            int pos=position();releasePlayer();pendingPosition=pos;ready=current()!=null;
            driverStatus="PCM paused · resumes at source position";
        }else try{if(media!=null&&ready&&media.isPlaying())media.pause();}catch(Exception ignored){}
        if(!transientLoss)abandonFocus();
        clearUsbPreference();routedOutput="Not playing";notifyChanges();updateNotification();
        if(foreground&&!transientLoss){try{stopForeground(STOP_FOREGROUND_DETACH);foreground=false;}catch(Exception ignored){}}
    }
    public void stopPlayback(){playOnReady=false;resumeOnGain=false;releasePlayer();pendingPosition=0;abandonFocus();endForeground();notifyChanges();stopSelf();}
    public void seek(int ms){
        int pos=Math.max(0,Math.min(ms,duration()));
        if(pcm!=null){prepareAt(isPlaying()||preparing&&playOnReady,pos,false,null);return;}
        if(ready&&media!=null)try{media.seekTo(pos);pendingPosition=pos;notifyChanges();}catch(Exception ignored){}
        else if(current()!=null){pendingPosition=pos;notifyChanges();}
    }
    public void next(boolean completion){
        ArrayList<Track> queue=queueTracks();if(queue.isEmpty())return;
        int pos=queueIndex(queue,current()==null?"":current().uri),next=pos+1;
        if(shuffle&&queue.size()>1){
            next=random.nextInt(queue.size()-1);if(next>=pos&&pos>=0)next++;
        }else if(next>=queue.size()){
            if(completion&&!repeat){pause();seek(0);endForeground();notifyChanges();return;}
            next=0;
        }
        if(next<0||next>=queue.size())next=0;
        Track t=queue.get(next);
        if(current()!=null&&t.uri.equals(current().uri)){
            if(completion&&!repeat){pause();seek(0);endForeground();notifyChanges();return;}
            if(pcm!=null){prepare(true);}else{seek(0);play();}return;
        }
        index=indexOf(t.uri);artwork=null;artFor="";save();prepare(true);
    }
    public void previous(){
        if(position()>3000){seek(0);return;}
        ArrayList<Track> queue=queueTracks();
        int pos=queueIndex(queue,current()==null?"":current().uri);
        if(pos>0){index=indexOf(queue.get(pos-1).uri);artwork=null;artFor="";save();prepare(true);}
        else seek(0);
    }
    // Saved collections use URI identities, never numeric indexes.
    private int indexOf(String uri){
        for(int i=0;i<tracks.size();i++)if(tracks.get(i).uri.equals(uri))return i;
        return -1;
    }
    private int queueIndex(List<Track> list,String uri){
        for(int i=0;i<list.size();i++)if(list.get(i).uri.equals(uri))return i;
        return -1;
    }
    private static JSONArray uriJson(List<String> values){
        JSONArray j=new JSONArray();for(String value:values)j.put(value);return j;
    }
    private JSONObject playlistJson(){
        JSONObject j=new JSONObject();
        for(Map.Entry<String,ArrayList<String>> item:playlists.entrySet())try{
            j.put(item.getKey(),uriJson(item.getValue()));
        }catch(Exception ignored){}
        return j;
    }
    private ArrayList<String> validUris(JSONArray array){
        ArrayList<String> result=new ArrayList<>();
        if(array==null)return result;
        HashSet<String> known=new HashSet<>();
        for(Track t:tracks)known.add(t.uri);
        LinkedHashSet<String> unique=new LinkedHashSet<>();
        for(int i=0;i<array.length();i++){
            String uri=array.optString(i,"");
            if(known.contains(uri))unique.add(uri);
        }
        result.addAll(unique);return result;
    }
    private void restoreCollections(){
        try{
            JSONObject j=new JSONObject(prefs.getString("playlists_v1","{}"));
            Iterator<String> keys=j.keys();
            while(keys.hasNext()){String name=keys.next();playlists.put(name,validUris(j.optJSONArray(name)));}
        }catch(Exception ignored){}
        try{recentPlayed.addAll(validUris(new JSONArray(prefs.getString("recent_v1","[]"))));}catch(Exception ignored){}
        try{scopedQueue.addAll(validUris(new JSONArray(prefs.getString("queue_v1","[]"))));}catch(Exception ignored){}
        queueName=scopedQueue.isEmpty()?"Library":prefs.getString("queue_name","Collection");
    }
    private ArrayList<Track> resolveUris(List<String> uris){
        HashMap<String,Track> library=new HashMap<>();for(Track t:tracks)library.put(t.uri,t);
        ArrayList<Track> result=new ArrayList<>();for(String uri:uris){Track t=library.get(uri);if(t!=null)result.add(t);}
        return result;
    }
    public ArrayList<Track> queueTracks(){
        return scopedQueue.isEmpty()?new ArrayList<>(tracks):resolveUris(scopedQueue);
    }
    public String queueTitle(){return queueName;}
    public void selectAll(String uri){
        scopedQueue.clear();queueName="Library";save();select(uri,true);
    }
    public void selectCollection(String uri,List<Track> collection,String name,boolean toggleCurrent){
        HashSet<String> known=new HashSet<>();for(Track t:tracks)known.add(t.uri);
        LinkedHashSet<String> ordered=new LinkedHashSet<>();
        for(Track t:collection)if(known.contains(t.uri))ordered.add(t.uri);
        if(!ordered.contains(uri))return;
        scopedQueue.clear();scopedQueue.addAll(ordered);
        queueName=name==null?"Collection":name;save();
        if(!toggleCurrent&&current()!=null&&current().uri.equals(uri)&&isPlaying()){notifyChanges();return;}
        select(uri,true);
    }
    private void rememberPlayed(){
        Track t=current();if(t==null)return;
        if(!recentPlayed.isEmpty()&&t.uri.equals(recentPlayed.get(0)))return;
        recentPlayed.remove(t.uri);recentPlayed.add(0,t.uri);
        while(recentPlayed.size()>100)recentPlayed.remove(recentPlayed.size()-1);
        prefs.edit().putString("recent_v1",uriJson(recentPlayed).toString()).apply();
    }
    public ArrayList<Track> recentlyPlayed(){return resolveUris(recentPlayed);}
    public ArrayList<Track> recentlyAdded(){
        ArrayList<Track> result=new ArrayList<>(tracks);
        Collections.reverse(result);if(result.size()>100)result.subList(100,result.size()).clear();
        return result;
    }
    public ArrayList<String> playlistNames(){
        ArrayList<String> names=new ArrayList<>(playlists.keySet());
        names.sort(String.CASE_INSENSITIVE_ORDER);return names;
    }
    public ArrayList<Track> playlistTracks(String name){
        ArrayList<String> uris=playlists.get(name);return uris==null?new ArrayList<>():resolveUris(uris);
    }
    public boolean createPlaylist(String name){
        name=name==null?"":name.trim();
        if(name.isEmpty()||name.length()>60)return false;
        for(String old:playlists.keySet())if(old.equalsIgnoreCase(name))return false;
        playlists.put(name,new ArrayList<>());save();notifyChanges();return true;
    }
    public boolean renamePlaylist(String old,String name){
        if(!playlists.containsKey(old)||name==null)return false;
        name=name.trim();if(name.isEmpty()||name.length()>60)return false;
        for(String key:playlists.keySet())if(!key.equals(old)&&key.equalsIgnoreCase(name))return false;
        ArrayList<String> values=playlists.remove(old);playlists.put(name,values);
        if(("Playlist: "+old).equals(queueName))queueName="Playlist: "+name;
        save();notifyChanges();return true;
    }
    public void deletePlaylist(String name){if(playlists.remove(name)!=null){save();notifyChanges();}}
    public void addToPlaylist(String name,List<Track> items){
        ArrayList<String> list=playlists.get(name);if(list==null)return;
        HashSet<String> known=new HashSet<>();for(Track t:tracks)known.add(t.uri);
        HashSet<String> seen=new HashSet<>(list);
        for(Track t:items)if(known.contains(t.uri)&&seen.add(t.uri))list.add(t.uri);
        save();notifyChanges();
    }
    public void removeFromPlaylist(String name,String uri){
        ArrayList<String> list=playlists.get(name);if(list!=null&&list.remove(uri)){save();notifyChanges();}
    }
    public boolean scanningLibraryTags(){return scanningTags;}
    public String tagScanStatus(){
        return scanningTags?"Reading music tags in background · "+tagScanDone+" / "+tagScanTotal:"Music tags up to date";
    }
    private void applyTagBatch(Map<Track,Track.Metadata> results,int done,boolean complete){
        if(destroyed)return;
        // Only main-thread mutations. Favorites, playlists and track URIs are untouched.
        for(Map.Entry<Track,Track.Metadata> entry:results.entrySet())entry.getKey().applyMetadata(entry.getValue());
        tagScanDone=done;
        long now=SystemClock.elapsedRealtime();
        if(complete||now-lastTagSave>=15000){save();lastTagSave=now;}
        if(complete)scanningTags=false;
        // Avoid rebuilding the entire library UI on every individual song.
        if(complete||now-lastTagRefresh>=4000){
            lastTagRefresh=now;notifyChanges();updateNotification();
        }
        if(complete)refreshLibraryTags(false);
    }
    public void refreshLibraryTags(boolean force){
        if(destroyed||scanningTags)return;
        ArrayList<Track> work=new ArrayList<>();
        for(Track t:tracks)if(force||t.metadataPending||!t.tagsScanned)work.add(t);
        if(work.isEmpty())return;
        scanningTags=true;tagScanTotal=work.size();tagScanDone=0;
        lastTagRefresh=lastTagSave=SystemClock.elapsedRealtime();
        tagExecutor.execute(()->{
            try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);}catch(Exception ignored){}
            LinkedHashMap<Track,Track.Metadata> batch=new LinkedHashMap<>();
            int done=0;long lastBatch=SystemClock.elapsedRealtime();
            for(Track t:work){
                if(Thread.currentThread().isInterrupted())return;
                batch.put(t,Track.readMetadata(this,t.getUri()));done++;
                long now=SystemClock.elapsedRealtime();
                if(done<work.size()&&(batch.size()>=64||now-lastBatch>=1800)){
                    final LinkedHashMap<Track,Track.Metadata> ready=new LinkedHashMap<>(batch);
                    final int processed=done;
                    tagsHandler.post(()->applyTagBatch(ready,processed,false));
                    batch.clear();lastBatch=now;
                }
            }
            final LinkedHashMap<Track,Track.Metadata> remaining=new LinkedHashMap<>(batch);
            final int processed=done;
            tagsHandler.post(()->applyTagBatch(remaining,processed,true));
        });
    }
    private void onFocus(int change){
        if(change==AudioManager.AUDIOFOCUS_LOSS){focusHeld=false;pauseInternal(false);}
        else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT){pauseInternal(true);}
        else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){if(pcm!=null&&pcm.bitPerfectRequestedToMixer())pauseInternal(true);else{ducked=true;applyVolume();}}
        else if(change==AudioManager.AUDIOFOCUS_GAIN){ducked=false;applyVolume();if(resumeOnGain){resumeOnGain=false;play();}}
    }
    private void abandonFocus(){if(focusHeld){try{manager.abandonAudioFocusRequest(focusRequest);}catch(Exception ignored){}focusHeld=false;}ducked=false;}
    public void setVolume(float v){volume=Math.max(0,Math.min(1,v));applyVolume();save();}
    private void applyVolume(){
        float v=ducked?volume*.2f:volume;
        if(pcm!=null)pcm.setVolume(v);
        if(media!=null)try{media.setVolume(v*nativeEqHeadroom,v*nativeEqHeadroom);}catch(Exception ignored){}
    }
    private void reconfigureAudio(){
        boolean active=isPlaying()||preparing&&playOnReady;
        int at=position();save();
        if(media!=null||pcm!=null||preparing)prepareAt(active,at,false,null);
        else{clearUsbPreference();driverStatus="Waiting for playback";notifyChanges();}
    }
    public void setHiFiMode(boolean enabled){setDriverMode(enabled?1:0);}
    public void setDriverMode(int mode){
        driverMode=Math.max(0,Math.min(2,mode));hiFiMode=driverMode!=0;
        if(!hiFiMode){bitPerfectMode=false;upsampleFactor=1;preferredPcmEncoding=0;}
        reconfigureAudio();
    }
    public void setUsbSourceRate(boolean enabled){
        usbSourceRate=enabled;reconfigureAudio();
    }
    public void setBitPerfect(boolean enable){
        bitPerfectMode=enable;
        if(enable){
            if(driverMode==0)driverMode=1;hiFiMode=true;upsampleFactor=1;preferredPcmEncoding=0;
            SoundDsp.Config bypass=sound.copy();bypass.sanitize(hiByDevice,true);sound=bypass;sound.save(prefs);
        }
        reconfigureAudio();
    }
    public void setUpsample(int factor){
        upsampleFactor=factor==2||factor==4?factor:1;
        if(upsampleFactor>1){bitPerfectMode=false;if(driverMode==0)driverMode=1;hiFiMode=true;}
        reconfigureAudio();
    }
    public void setPcmEncoding(int encoding){
        preferredPcmEncoding=encoding==0||pcmBits(encoding)>0?encoding:0;
        if(preferredPcmEncoding!=0){
            bitPerfectMode=false;if(driverMode==0)driverMode=1;hiFiMode=true;
        }
        reconfigureAudio();
    }
    public String pcmEncodingChoice(){
        return preferredPcmEncoding==0?"Auto":PcmDriver.encoding(preferredPcmEncoding);
    }
    public String driverChoice(){return driverMode==0?"Android":driverMode==2?"Hi-Res PCM":"Auto detect";}
    public String driverStatus(){return driverStatus;}
    public String driverFlag(){
        if(preparing)return "Detecting";
        if(pcm!=null&&ready)return isPlaying()?"PCM active":"PCM ready";
        if(driverMode==0)return "Off";
        return "Auto / standby";
    }
    public String bitPerfectStatus(){
        if(!bitPerfectMode)return "Off";
        if(Build.VERSION.SDK_INT<34)return "Android 14+ required";
        if(pcm==null)return "Requested · not active";
        return pcm.mixerStatus();
    }
    public boolean fixedAppVolume(){return pcm!=null&&pcm.bitPerfectRequestedToMixer();}
    public String streamFormat(){return pcm!=null?pcm.streamFormat():"Managed by Android · not reported";}
    public String decodedFormat(){return pcm!=null?pcm.decodedFormat():"Not reported";}
    public String decoderQuality(){return pcm!=null?pcm.decoderQuality():"Not reported";}
    public String directStatus(){return pcm!=null?pcm.directStatus():"Not checked (Android player)";}
    public String upsampleChoice(){return upsampleFactor==1?"Off":upsampleFactor+"×";}
    public String upsampleStatus(){return pcm!=null?pcm.upsampleStatus():upsampleFactor>1?"Requested · not active":"Off";}
    public String androidSampleRate(){
        try{
            String property=manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
            if(property!=null){int hz=Integer.parseInt(property);if(hz>0)return kHz(hz);}
        }catch(Exception ignored){}
        return "Not reported";
    }
    public String routeCapabilities(){
        AudioDeviceInfo d=pcm!=null?pcm.route():null;
        if(d==null&&media!=null&&Build.VERSION.SDK_INT>=28)try{d=media.getRoutedDevice();}catch(Exception ignored){}
        if(d==null)d=PcmDriver.predictedRoute(manager,musicAttributes);
        if(d==null)return "No route details";
        ArrayList<String> values=new ArrayList<>();
        for(int n:d.getSampleRates())if(n>0)values.add(kHz(n));
        return values.isEmpty()?"Sample rates not advertised":android.text.TextUtils.join(", ",values);
    }
    public String routeFormats(){
        AudioDeviceInfo d=pcm!=null?pcm.route():null;
        if(d==null&&media!=null&&Build.VERSION.SDK_INT>=28)try{d=media.getRoutedDevice();}catch(Exception ignored){}
        if(d==null)d=PcmDriver.predictedRoute(manager,musicAttributes);
        if(d==null)return "No route details";
        LinkedHashSet<String> values=new LinkedHashSet<>();
        for(int n:d.getEncodings())if(pcmBits(n)>0)values.add(PcmDriver.encoding(n));
        return values.isEmpty()?"PCM formats not advertised":android.text.TextUtils.join(", ",values);
    }
    public String bufferStatus(){return pcm!=null?pcm.underruns()+" underruns":"Not reported";}
    public String sourceFlag(){
        if(current()==null)return "No track selected";
        if(infoLoading)return "Detecting";
        if(sourceInfo.rate>48000||sourceInfo.lossless&&sourceInfo.bits>16)return "Hi-Res source detected";
        if(sourceInfo.rate<=0)return "Unknown";
        return "Standard-resolution source";
    }

    public String sourceResolution(){
        if(current()==null)return "No track selected";
        if(infoLoading)return "Reading audio details…";
        if(sourceInfo.rate<=0&&sourceInfo.bits<=0)return "Resolution unavailable";
        ArrayList<String> parts=new ArrayList<>();
        if(sourceInfo.bits>0)parts.add(sourceInfo.bits+"-bit");
        if(sourceInfo.rate>0)parts.add(kHz(sourceInfo.rate));
        if(sourceInfo.channels>0)parts.add(sourceInfo.channels==1?"Mono":sourceInfo.channels==2?"Stereo":sourceInfo.channels+" channels");
        return android.text.TextUtils.join(" · ",parts);
    }
    public String sourceQualityLabel(){
        if(sourceInfo.lossless&&(sourceInfo.bits>16||sourceInfo.rate>48000))return "Hi-Res lossless source";
        if(sourceInfo.lossless)return "Lossless source";
        if(sourceInfo.mime!=null&&(sourceInfo.mime.equals("audio/mpeg")||sourceInfo.mime.equals("audio/mp4a-latm")||sourceInfo.mime.equals("audio/opus")||sourceInfo.mime.equals("audio/vorbis")))return "Lossy source";
        return "Source audio";
    }
    public String sourceDetails(){
        Track t=current();
        if(t==null)return "No track selected. Add music in Settings.";
        if(infoLoading)return "Reading audio details…";
        StringBuilder b=new StringBuilder();
        b.append(t.title).append("\n\nFormat: ").append(sourceInfo.codec==null?t.format:sourceInfo.codec);
        b.append("\nSample rate: ").append(sourceInfo.rate>0?kHz(sourceInfo.rate):"Unknown");
        b.append("\nSource bit depth: ").append(sourceInfo.bits>0?sourceInfo.bits+"-bit":"Unknown / not reported");
        b.append("\nChannels: ").append(sourceInfo.channels>0?String.valueOf(sourceInfo.channels):"Unknown");
        b.append("\nEncoded bitrate: ").append(sourceInfo.bitrate>0?Math.round(sourceInfo.bitrate/1000.0)+" kbps":"Unknown");
        b.append("\nQuality: ").append(sourceQualityLabel());
        b.append("\n\nOutput route: ").append(routedOutput);
        b.append("\nDriver: ").append(driverStatus());
        b.append("\nPCM format preference: ").append(pcmEncodingChoice());
        b.append("\nPCM decoded: ").append(decodedFormat());
        b.append("\nDecoder resolution: ").append(decoderQuality());
        b.append("\nPCM stream: ").append(streamFormat());
        b.append("\nAndroid native/optimal rate: ").append(androidSampleRate());
        b.append("\nDirect capability: ").append(directStatus());
        b.append("\nUSB preference: ").append(usbPreferenceStatus());
        b.append("\nBit-perfect: ").append(bitPerfectStatus());
        b.append("\nUpsampling: ").append(upsampleStatus());
        b.append("\nRoute rates: ").append(routeCapabilities());
        b.append("\nRoute PCM formats: ").append(routeFormats());
        b.append("\nPCM buffer: ").append(bufferStatus());
        b.append("\n\nSource resolution is not a measurement of the DAC output.");
        return b.toString();
    }
    public String outputRoute(){
        if(isPlaying())return routedOutput;
        AudioDeviceInfo predicted=PcmDriver.predictedRoute(manager,musicAttributes);
        return predicted==null?"Not playing":"Detected: "+routeDescription(predicted)+" (not playing)";
    }
    public String usbPreferenceStatus(){
        if(pcm!=null)return pcm.mixerStatus();
        if(bitPerfectMode)return "Bit-perfect requires matching PCM driver";
        if(!hiFiMode||!usbSourceRate)return "Off";
        if(Build.VERSION.SDK_INT<34)return "Requires Android 14+";
        if(!isPlaying())return "Waiting for playback";
        return mixerStatus;
    }
    private static String kHz(int hz){
        return hz%1000==0?(hz/1000)+" kHz":String.format(Locale.US,"%.1f kHz",hz/1000.0);
    }
    private void requestSourceInfo(){
        if(destroyed)return;
        Track track=current();
        String uri=track==null?"":track.uri;
        if(uri.equals(infoUri))return;
        infoUri=uri;
        if(audioInfoJob!=null)audioInfoJob.cancel(true);
        sourceInfo=new AudioInfo();infoLoading=!uri.isEmpty();
        if(uri.isEmpty())return;
        final String key=uri;
        final android.net.Uri source=track.getUri();
        audioInfoJob=audioInfoExecutor.submit(()->{
            AudioInfo result=AudioInfo.read(this,source);
            audioHandler.post(()->{
                if(destroyed||!key.equals(infoUri))return;
                sourceInfo=result;infoLoading=false;
                if(isPlaying())updateOutputPreference();
                notifyChanges();
            });
        });
    }

    private void clearUsbPreference(){
        if(Build.VERSION.SDK_INT>=34&&mixerDevice!=null){
            try{manager.clearPreferredMixerAttributes(musicAttributes,mixerDevice);}catch(Exception ignored){}
        }
        mixerDevice=null;mixerAttempt="";mixerStatus="Not requested";
    }
    private boolean isUsb(AudioDeviceInfo device){
        int type=device.getType();
        return type==AudioDeviceInfo.TYPE_USB_DEVICE||type==AudioDeviceInfo.TYPE_USB_HEADSET||
                type==AudioDeviceInfo.TYPE_USB_ACCESSORY;
    }
    private static int pcmBits(int encoding){
        if(encoding==AudioFormat.ENCODING_PCM_16BIT)return 16;
        if(encoding==AudioFormat.ENCODING_PCM_8BIT)return 8;
        if(Build.VERSION.SDK_INT>=31){
            if(encoding==AudioFormat.ENCODING_PCM_24BIT_PACKED)return 24;
            if(encoding==AudioFormat.ENCODING_PCM_32BIT)return 32;
        }
        if(encoding==AudioFormat.ENCODING_PCM_FLOAT)return 32;
        return 0;
    }
    private String routeDescription(AudioDeviceInfo route){
        if(route==null)return "Android default output";
        String type;
        switch(route.getType()){
            case AudioDeviceInfo.TYPE_USB_DEVICE:case AudioDeviceInfo.TYPE_USB_HEADSET:case AudioDeviceInfo.TYPE_USB_ACCESSORY:type="USB audio";break;
            case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:case AudioDeviceInfo.TYPE_WIRED_HEADSET:type="Wired audio";break;
            case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:case AudioDeviceInfo.TYPE_BLE_HEADSET:case AudioDeviceInfo.TYPE_BLE_SPEAKER:case AudioDeviceInfo.TYPE_HEARING_AID:type="Bluetooth";break;
            case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:type="Device speaker";break;
            default:type="Audio output";
        }
        CharSequence name=route.getProductName();
        return name==null||name.length()==0?type:type+" · "+name;
    }
    private void updateOutputPreference(){
        if(pcm!=null){
            routedOutput=isPlaying()?routeDescription(pcm.route()):"Not playing";
            return;
        }
        if(!isPlaying()||media==null){clearUsbPreference();routedOutput="Not playing";return;}
        AudioDeviceInfo route=null;
        if(Build.VERSION.SDK_INT>=28)try{route=media.getRoutedDevice();}catch(Exception ignored){}
        routedOutput=routeDescription(route);
        if(!hiFiMode||!usbSourceRate||bitPerfectMode||Build.VERSION.SDK_INT<34){
            clearUsbPreference();return;
        }
        if(route==null||!isUsb(route)){
            clearUsbPreference();mixerStatus="Waiting for USB DAC route";return;
        }
        if(sourceInfo.rate<=0||sourceInfo.channels<=0){
            clearUsbPreference();mixerStatus="Source rate not available yet";return;
        }
        // Only request DEFAULT mixer behavior, never assert bit-perfect.
        // The system may still choose another format for MediaPlayer.
        String signature=route.getId()+":"+sourceInfo.rate+":"+sourceInfo.channels+":"+sourceInfo.bits;
        if(signature.equals(mixerAttempt))return;
        clearUsbPreference();
        mixerAttempt=signature;
        try{
            AudioMixerAttributes best=null;int bestScore=Integer.MAX_VALUE;
            for(AudioMixerAttributes attr:manager.getSupportedMixerAttributes(route)){
                if(attr.getMixerBehavior()!=AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT)continue;
                AudioFormat fmt=attr.getFormat();
                if(fmt.getSampleRate()!=sourceInfo.rate||fmt.getChannelCount()!=sourceInfo.channels)continue;
                int bits=pcmBits(fmt.getEncoding());
                if(bits==0)continue;
                if(sourceInfo.bits>0&&bits<sourceInfo.bits)continue;
                int wanted=sourceInfo.bits>0?sourceInfo.bits:16;
                int score=Math.abs(bits-wanted);
                if(score<bestScore){best=attr;bestScore=score;}
            }
            if(best==null){mixerStatus="No matching USB mixer format";return;}
            if(manager.setPreferredMixerAttributes(musicAttributes,route,best)){
                mixerDevice=route;
                mixerStatus="Requested "+kHz(best.getFormat().getSampleRate())+" / "+pcmBits(best.getFormat().getEncoding())+"-bit PCM";
            }else mixerStatus="USB preference rejected by Android";
        }catch(Exception|LinkageError e){mixerStatus="USB mixer configuration unavailable";}
    }

    // Source metadata; all reads run off the UI thread. Unknown fields stay unknown.
    static final class AudioInfo {
        int rate,bits,channels,bitrate;
        String mime,codec;
        boolean lossless;
        private static int getInt(MediaFormat format,String key){
            try{return format.containsKey(key)?format.getInteger(key):0;}catch(Exception e){return 0;}
        }
        static AudioInfo read(Context context,android.net.Uri uri){
            AudioInfo out=new AudioInfo();
            MediaExtractor extractor=new MediaExtractor();
            try{
                extractor.setDataSource(context,uri,null);
                for(int i=0;i<extractor.getTrackCount();i++){
                    MediaFormat f=extractor.getTrackFormat(i);
                    String mime=f.getString(MediaFormat.KEY_MIME);
                    if(mime==null||!mime.startsWith("audio/"))continue;
                    out.mime=mime;out.codec=mime.startsWith("audio/")?mime.substring(6).toUpperCase(Locale.ROOT):mime;
                    out.rate=getInt(f,MediaFormat.KEY_SAMPLE_RATE);
                    out.channels=getInt(f,MediaFormat.KEY_CHANNEL_COUNT);
                    out.bitrate=getInt(f,MediaFormat.KEY_BIT_RATE);
                    if("audio/flac".equals(mime)){out.lossless=true;out.codec="FLAC";}
                    else if("audio/alac".equals(mime)){out.lossless=true;out.codec="ALAC";}
                    else if("audio/raw".equals(mime)){
                        out.lossless=true;
                        if(Build.VERSION.SDK_INT>=24){
                            int encoding=getInt(f,MediaFormat.KEY_PCM_ENCODING);
                            out.bits=pcmBits(encoding);
                        }
                    }else if("audio/mpeg".equals(mime))out.codec="MP3";
                    else if("audio/mp4a-latm".equals(mime))out.codec="AAC";
                    break;
                }
            }catch(Exception ignored){}finally{try{extractor.release();}catch(Exception ignored){}}
            // Parse actual lossless file headers instead of guessing from an extension.
            try(InputStream input=context.getContentResolver().openInputStream(uri)){
                if(input!=null){
                    ByteArrayOutputStream header=new ByteArrayOutputStream();
                    byte[] block=new byte[4096];
                    while(header.size()<65536&&!Thread.currentThread().isInterrupted()){
                        int n=input.read(block,0,Math.min(block.length,65536-header.size()));
                        if(n<=0)break;header.write(block,0,n);
                    }
                    parseHeader(header.toByteArray(),out);
                }
            }catch(Exception ignored){}
            return out;
        }
        private static boolean tag(byte[] b,int at,String tag){
            if(at<0||at+tag.length()>b.length)return false;
            for(int i=0;i<tag.length();i++)if((b[at+i]&255)!=tag.charAt(i))return false;
            return true;
        }
        private static int u(byte[] b,int i){return b[i]&255;}
        private static int le16(byte[] b,int i){return u(b,i)|(u(b,i+1)<<8);}
        private static long le32(byte[] b,int i){return (long)u(b,i)|((long)u(b,i+1)<<8)|((long)u(b,i+2)<<16)|((long)u(b,i+3)<<24);}
        private static void parseHeader(byte[] b,AudioInfo out){
            if(b.length>=42&&tag(b,0,"fLaC")&&(u(b,4)&127)==0&&u(b,5)==0&&u(b,6)==0&&u(b,7)==34){
                int rate=(u(b,18)<<12)|(u(b,19)<<4)|(u(b,20)>>4);
                int channels=((u(b,20)>>1)&7)+1;
                int bits=(((u(b,20)&1)<<4)|(u(b,21)>>4))+1;
                if(rate>0){out.rate=rate;out.channels=channels;out.bits=bits;out.lossless=true;out.codec="FLAC";}
                return;
            }
            if(b.length>=28&&tag(b,0,"RIFF")&&tag(b,8,"WAVE")){
                for(int at=12;at+8<=b.length;){
                    long length=le32(b,at+4);
                    int pos=at+8;
                    if(tag(b,at,"fmt ")&&length>=16&&pos+16<=b.length){
                        int format=le16(b,pos),bits=le16(b,pos+14);
                        if(format==0xfffe&&length>=40&&pos+40<=b.length){
                            format=le16(b,pos+24);
                            int valid=le16(b,pos+18);
                            if(valid>0&&valid<=bits)bits=valid;
                        }
                        if(format==1||format==3){
                            long rate=le32(b,pos+4);
                            if(rate>0&&rate<=Integer.MAX_VALUE){
                                out.rate=(int)rate;out.channels=le16(b,pos+2);out.bits=bits;
                                out.lossless=true;out.codec=format==3?"WAV float PCM":"WAV PCM";
                            }
                        }
                        return;
                    }
                    long next=(long)pos+length+(length&1);
                    if(next<=at||next>b.length)break;
                    at=(int)next;
                }
            }
        }
    }

    private void fail(String message){error=message;releasePlayer();abandonFocus();endForeground();notifyChanges();}
    private void releasePlayer(){releaseNativeEq();if(pcm!=null){PcmDriver previous=pcm;pcm=null;previous.release();}clearUsbPreference();routedOutput="Not playing";if(media!=null){try{media.reset();media.release();}catch(Exception ignored){}media=null;}ready=false;preparing=false;}
    private void updateSession(){if(session==null)return;Track t=current();if(t!=null){MediaMetadata.Builder meta=new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,t.title).putString(MediaMetadata.METADATA_KEY_ARTIST,t.artist).putString(MediaMetadata.METADATA_KEY_ALBUM,t.album).putLong(MediaMetadata.METADATA_KEY_DURATION,t.duration);if(artwork!=null)meta.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,artwork);session.setMetadata(meta.build());}
        int state=isPlaying()?PlaybackState.STATE_PLAYING:preparing?PlaybackState.STATE_BUFFERING:t==null?PlaybackState.STATE_NONE:PlaybackState.STATE_PAUSED;session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS|PlaybackState.ACTION_SEEK_TO|PlaybackState.ACTION_STOP).setState(state,position(),isPlaying()?1f:0f).build());}
    private PendingIntent command(String a,int code){return PendingIntent.getService(this,code,new Intent(this,PlaybackService.class).setAction(a),PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);}
    private Notification notification(){
        Track t=current();Intent ui=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content=PendingIntent.getActivity(this,8,ui,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        boolean playing=isPlaying();Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(t==null?"Haze":t.title).setContentText(t==null?"Your music player":t.artist).setContentIntent(content).setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(playing).setOnlyAlertOnce(true)
                .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous,"Previous",command(ACTION_PREV,1)).build()).addAction(new Notification.Action.Builder(playing?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play,playing?"Pause":"Play",command(playing?ACTION_PAUSE:ACTION_PLAY,2)).build()).addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next,"Next",command(ACTION_NEXT,3)).build()).setDeleteIntent(command(ACTION_STOP,4)).setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2));
        if(artwork!=null)b.setLargeIcon(artwork);return b.build();
    }
    private void updateNotification(){if(notificationVisible)try{getSystemService(NotificationManager.class).notify(NOTIFICATION,notification());}catch(Exception ignored){}}
    private void endForeground(){if(foreground){stopForeground(STOP_FOREGROUND_REMOVE);foreground=false;}if(notificationVisible){try{getSystemService(NotificationManager.class).cancel(NOTIFICATION);}catch(Exception ignored){}notificationVisible=false;}}
    @Override public void onDestroy(){destroyed=true;tagExecutor.shutdownNow();tagsHandler.removeCallbacksAndMessages(null);if(audioInfoJob!=null)audioInfoJob.cancel(true);audioInfoExecutor.shutdownNow();audioHandler.removeCallbacksAndMessages(null);try{unregisterReceiver(noisy);}catch(Exception ignored){}releasePlayer();abandonFocus();endForeground();if(session!=null){session.setActive(false);session.release();}super.onDestroy();}
}

