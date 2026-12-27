package com.saksham.haze;

import android.content.Context;
import android.media.*;
import android.net.Uri;
import android.os.*;
import java.io.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/**
 * Optional streaming PCM engine. AudioTrack's configured stream format and Android's
 * mixer preference are reported separately from physical DAC measurements.
 */
final class PcmDriver {
    interface Listener {
        void ready(PcmDriver d);
        void completed(PcmDriver d);
        void fallback(PcmDriver d,String reason);
        void routeChanged(PcmDriver d);
    }
    private final Context context;
    private final Uri uri;
    private final AudioManager manager;
    private final AudioAttributes attrs;
    private final Handler main;
    private final Listener listener;
    private final int initialMs, mode, factor, requestedEncoding;
    private final boolean usbRate, bitPerfect;
    private volatile boolean released, playing;
    private volatile AudioTrack track;
    private volatile int durationMs, streamRate, streamEncoding, channels, decoderRate, decoderEncoding, sourceRate, sourceBits;
    private volatile String mixerStatus="Not configured", directStatus="Not checked", upsampleStatus="Off";
    private volatile int bitPerfectDeviceId=-1;
    private volatile AudioDeviceInfo requestedDevice;
    private volatile float volume;
    private volatile boolean initialized;
    private int previousRouteId=-1;
    private final Object state=new Object();
    // USB mixer preferences are app-scoped. Prevent an old worker clearing a newer request.
    private static final Object MIXER_LOCK=new Object();
    private static PcmDriver mixerOwner;
    private AudioDeviceInfo mixerDevice;
    private Thread worker;
    private long framesWritten;
    private volatile long positionBaseMs, finalPositionMs;
    private Upsampler resampler;
    private volatile SoundDsp.Config sound;
    private SoundDsp.Processor soundProcessor;
    void setSound(SoundDsp.Config config){sound=config;}

    PcmDriver(Context c,Uri source,AudioManager m,AudioAttributes a,Handler h,Listener l,
              int mode,boolean usbRate,boolean bitPerfect,int factor,int requestedEncoding,int initialMs,float volume,SoundDsp.Config sound) {
        context=c.getApplicationContext();uri=source;manager=m;attrs=a;main=h;listener=l;
        this.mode=mode;this.usbRate=usbRate;this.bitPerfect=bitPerfect;this.factor=factor;this.requestedEncoding=requestedEncoding;
        this.sound=sound;this.initialMs=Math.max(0,initialMs);positionBaseMs=this.initialMs;this.volume=volume;
    }
    void prepare(){worker=new Thread(this::run,"Lavender PCM");worker.start();}
    boolean isPlaying(){return playing&&!released&&initialized;}
    int duration(){return durationMs;}
    int position(){
        AudioTrack t=track;
        long p=t==null?Math.max(positionBaseMs,finalPositionMs):positionBaseMs;
        if(t!=null&&streamRate>0)try{p+=(t.getPlaybackHeadPosition()&0xffffffffL)*1000L/streamRate;}catch(Exception ignored){}
        return (int)Math.min(Integer.MAX_VALUE,durationMs>0?Math.min(p,durationMs):p);
    }
    void start(){synchronized(state){if(!released){playing=true;state.notifyAll();}}}
    void setVolume(float value){
        // Bit-perfect USB mode deliberately avoids app volume processing.
        volume=value;
        AudioTrack t=track;if(t!=null&&!released)try{t.setVolume(bitPerfectDeviceId>=0?1f:volume);}catch(Exception ignored){}
    }
    void release(){
        synchronized(state){released=true;playing=false;state.notifyAll();}
        AudioTrack t=track;
        if(t!=null)try{t.pause();t.flush();}catch(Exception ignored){}
        clearMixer();
        if(worker!=null)worker.interrupt();
    }
    AudioDeviceInfo route(){AudioTrack t=track;try{return t==null?null:t.getRoutedDevice();}catch(Exception e){return null;}}
    String streamFormat(){return streamRate<=0?"Not initialized":rate(streamRate)+" / "+encoding(streamEncoding)+" / "+(channels==1?"Mono":"Stereo");}
    String decodedFormat(){return decoderRate<=0?"Not initialized":rate(decoderRate)+" / "+encoding(decoderEncoding);}
    String directStatus(){return directStatus;}
    String decoderQuality(){
        if(decoderRate<=0)return "Not initialized";
        if(sourceRate>0&&decoderRate<sourceRate)return "Decoder rate below source";
        int precision=decoderEncoding==AudioFormat.ENCODING_PCM_FLOAT?24:bytes(decoderEncoding)*8;
        if(sourceBits>0&&precision<sourceBits)return "Decoder precision below source ("+precision+" vs "+sourceBits+" bits)";
        return sourceBits>0?"Decoded format retains source rate/depth capacity":"Source depth unknown";
    }
    String upsampleStatus(){return upsampleStatus;}
    int underruns(){AudioTrack t=track;try{return t==null?0:t.getUnderrunCount();}catch(Exception e){return 0;}}
    boolean isBitPerfectActive(){
        AudioDeviceInfo d=route();return bitPerfectDeviceId>=0&&d!=null&&d.getId()==bitPerfectDeviceId&&isPlaying();
    }
    boolean bitPerfectRequestedToMixer(){return bitPerfectDeviceId>=0;}
    String mixerStatus(){
        if(bitPerfectDeviceId>=0&&isPlaying()){
            AudioDeviceInfo d=route();
            if(d!=null&&d.getId()!=bitPerfectDeviceId)return "USB route changed; bit-perfect not active";
            if(d==null)return "Bit-perfect preference accepted; waiting for route";
            return "USB bit-perfect preference accepted; matching stream";
        }
        return mixerStatus;
    }
    private static String rate(int n){return String.format(Locale.US,"%.1f kHz",n/1000.0).replace(".0 kHz"," kHz");}
    static String encoding(int e){
        if(e==AudioFormat.ENCODING_PCM_FLOAT)return "32-bit float";
        if(e==AudioFormat.ENCODING_PCM_24BIT_PACKED)return "24-bit PCM";
        if(e==AudioFormat.ENCODING_PCM_32BIT)return "32-bit PCM";
        if(e==AudioFormat.ENCODING_PCM_16BIT)return "16-bit PCM";
        if(e==AudioFormat.ENCODING_PCM_8BIT)return "8-bit PCM";
        return "Unknown PCM";
    }
    private static int bytes(int enc){
        if(enc==AudioFormat.ENCODING_PCM_8BIT)return 1;
        if(enc==AudioFormat.ENCODING_PCM_16BIT)return 2;
        if(enc==AudioFormat.ENCODING_PCM_24BIT_PACKED)return 3;
        if(enc==AudioFormat.ENCODING_PCM_32BIT||enc==AudioFormat.ENCODING_PCM_FLOAT)return 4;
        return 0;
    }
    static boolean isUsb(AudioDeviceInfo d){
        if(d==null)return false;
        int t=d.getType();return t==AudioDeviceInfo.TYPE_USB_DEVICE||t==AudioDeviceInfo.TYPE_USB_HEADSET||t==AudioDeviceInfo.TYPE_USB_ACCESSORY;
    }
    private static boolean bluetooth(AudioDeviceInfo d){
        if(d==null)return false;
        int t=d.getType();
        return t==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP||t==AudioDeviceInfo.TYPE_BLUETOOTH_SCO||
                t==AudioDeviceInfo.TYPE_BLE_HEADSET||t==AudioDeviceInfo.TYPE_BLE_SPEAKER||
                t==AudioDeviceInfo.TYPE_BLE_BROADCAST||t==AudioDeviceInfo.TYPE_HEARING_AID;
    }
    static AudioDeviceInfo predictedRoute(AudioManager manager,AudioAttributes attrs){
        if(Build.VERSION.SDK_INT>=33)try{
            List<AudioDeviceInfo> devices=manager.getAudioDevicesForAttributes(attrs);
            if(devices.size()==1)return devices.get(0);
        }catch(Exception ignored){}
        return null;
    }
    private void check() {if(released||Thread.currentThread().isInterrupted())throw new CancellationException();}
    private boolean waitPlaying() throws InterruptedException{
        synchronized(state){while(!released&&!playing)state.wait();return !released;}
    }
    private void notifyReady(){initialized=true;main.post(()->{if(!released)listener.ready(this);});}
    private void run(){
        PowerManager.WakeLock wake=null;
        try{
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            PlaybackService.AudioInfo info=PlaybackService.AudioInfo.read(context,uri);
            check();
            boolean highResolution=info.rate>48000||info.lossless&&info.bits>16;
            requestedDevice=predictedRoute(manager,attrs);
            if(mode==1&&!highResolution&&!bitPerfect&&factor==1&&requestedEncoding==0&&!(usbRate&&isUsb(requestedDevice)))
                throw new IOException("Auto: standard-resolution source");
            if(bluetooth(requestedDevice)&&mode==1)
                throw new IOException("Auto: Bluetooth uses Android's audio route");
            PowerManager pm=(PowerManager)context.getSystemService(Context.POWER_SERVICE);
            if(pm!=null){wake=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Lavender:PCM");wake.setReferenceCounted(false);}
            if(info.codec!=null&&info.codec.startsWith("WAV")){
                try(WavSource wav=WavSource.open(context,uri)){
                    durationMs=wav.duration();
                    long startFrame=Math.min(wav.frames,(long)initialMs*wav.rate/1000L);
                    wav.seek(startFrame);
                    positionBaseMs=startFrame*1000L/wav.rate;
                    setup(wav.rate,wav.channels,wav.encoding,info);
                    notifyReady();
                    int frameBytes=wav.channels*bytes(wav.encoding);
                    byte[] buffer=new byte[2048*frameBytes];
                    while(wav.remaining>0){
                        check();int n=wav.read(buffer);
                        if(n<=0)break;
                        write(ByteBuffer.wrap(buffer,0,n),wake);
                    }
                    drain(wake);
                }
            }else{
                decode(info,wake);
            }
            check();
            main.post(()->{if(!released)listener.completed(this);});
        }catch(CancellationException|InterruptedException ignored){}
        catch(Exception|LinkageError e){
            if(!released){
                String message=e.getMessage();
                if(message==null||message.isEmpty())message=e.getClass().getSimpleName();
                final String why=message;
                main.post(()->{if(!released)listener.fallback(this,why);});
            }
        }finally{
            if(wake!=null&&wake.isHeld())try{wake.release();}catch(Exception ignored){}
            finalPositionMs=position();
            AudioTrack t=track;
            if(t!=null)try{t.stop();}catch(Exception ignored){}
            if(t!=null)try{t.release();}catch(Exception ignored){}
            track=null;clearMixer();
        }
    }
    private void decode(PlaybackService.AudioInfo info,PowerManager.WakeLock wake) throws Exception{
        MediaExtractor ex=new MediaExtractor();MediaCodec codec=null;
        try{
            ex.setDataSource(context,uri,null);
            MediaFormat in=null;
            for(int i=0;i<ex.getTrackCount();i++){
                MediaFormat f=ex.getTrackFormat(i);String mime=f.getString(MediaFormat.KEY_MIME);
                if(mime!=null&&mime.startsWith("audio/")){ex.selectTrack(i);in=f;break;}
            }
            if(in==null)throw new IOException("No supported audio stream");
            if(in.containsKey(MediaFormat.KEY_DURATION))durationMs=(int)Math.min(Integer.MAX_VALUE,in.getLong(MediaFormat.KEY_DURATION)/1000L);
            int seekMs=durationMs>0?Math.min(initialMs,durationMs):initialMs;
            long seekUs=seekMs*1000L;
            if(seekMs>0)ex.seekTo(seekUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            String mime=in.getString(MediaFormat.KEY_MIME);
            if("audio/raw".equals(mime)){
                int enc=number(in,MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT);
                int r=in.getInteger(MediaFormat.KEY_SAMPLE_RATE),ch=in.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                setup(r,ch,enc,info);positionBaseMs=seekMs;notifyReady();
                ByteBuffer buffer=ByteBuffer.allocateDirect(256*1024);
                while(true){
                    check();buffer.clear();int size=ex.readSampleData(buffer,0);if(size<0)break;
                    buffer.position(0);buffer.limit(size);
                    trimAndWrite(buffer,ex.getSampleTime(),seekUs,wake);ex.advance();
                }
                drain(wake);return;
            }
            codec=MediaCodec.createDecoderByType(mime);
            int wanted=(info.lossless&&info.bits>16&&Build.VERSION.SDK_INT>=31)?AudioFormat.ENCODING_PCM_32BIT:0;
            if(wanted==0&&info.lossless&&info.bits>16&&!bitPerfect)wanted=AudioFormat.ENCODING_PCM_FLOAT;
            if(wanted!=0){
                try{in.setInteger(MediaFormat.KEY_PCM_ENCODING,wanted);codec.configure(in,null,null,0);}
                catch(Exception unsupported){
                    codec.release();codec=MediaCodec.createDecoderByType(mime);
                    if(!bitPerfect&&wanted!=AudioFormat.ENCODING_PCM_FLOAT){
                        try{in.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_FLOAT);codec.configure(in,null,null,0);}
                        catch(Exception floatUnsupported){codec.release();codec=MediaCodec.createDecoderByType(mime);in.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT);codec.configure(in,null,null,0);}
                    }else{in.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT);codec.configure(in,null,null,0);}
                }
            }else codec.configure(in,null,null,0);
            codec.start();
            MediaCodec.BufferInfo bi=new MediaCodec.BufferInfo();
            boolean fed=false,ended=false;int idle=0;
            while(!ended){
                check();boolean progressed=false;
                if(!fed){
                    int i=codec.dequeueInputBuffer(10000);
                    if(i>=0){
                        ByteBuffer input=codec.getInputBuffer(i);if(input==null)throw new IOException("Decoder input unavailable");
                        input.clear();int size=ex.readSampleData(input,0);
                        if(size<0){codec.queueInputBuffer(i,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);fed=true;}
                        else{codec.queueInputBuffer(i,0,size,Math.max(0,ex.getSampleTime()),0);ex.advance();}
                        progressed=true;
                    }
                }
                int o=codec.dequeueOutputBuffer(bi,10000);
                if(o==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    MediaFormat f=codec.getOutputFormat();
                    if(track==null){
                        setup(f.getInteger(MediaFormat.KEY_SAMPLE_RATE),f.getInteger(MediaFormat.KEY_CHANNEL_COUNT),number(f,MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT),info);
                        positionBaseMs=seekMs;notifyReady();
                    }else if(f.getInteger(MediaFormat.KEY_SAMPLE_RATE)!=decoderRate||f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)!=channels||
                            number(f,MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)!=decoderEncoding)throw new IOException("Decoder format changed");
                    progressed=true;
                }else if(o>=0){
                    try{
                        if(bi.size>0&&(bi.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                            if(track==null){
                                MediaFormat f=codec.getOutputFormat();
                                setup(f.getInteger(MediaFormat.KEY_SAMPLE_RATE),f.getInteger(MediaFormat.KEY_CHANNEL_COUNT),number(f,MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT),info);
                                positionBaseMs=seekMs;notifyReady();
                            }
                            ByteBuffer data=codec.getOutputBuffer(o);if(data==null)throw new IOException("Decoder output unavailable");
                            data.position(bi.offset);data.limit(bi.offset+bi.size);
                            trimAndWrite(data.slice(),bi.presentationTimeUs,seekUs,wake);
                        }
                        ended=(bi.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    }finally{codec.releaseOutputBuffer(o,false);}
                    progressed=true;
                }
                if(progressed)idle=0;else if(++idle>500)throw new IOException("PCM decoder timed out");
            }
            if(track==null)throw new IOException("Decoder produced no PCM");
            drain(wake);
        }finally{
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}try{codec.release();}catch(Exception ignored){}}
            ex.release();
        }
    }
    private static int number(MediaFormat f,String key,int fallback){try{return f.containsKey(key)?f.getInteger(key):fallback;}catch(Exception e){return fallback;}}
    private void trimAndWrite(ByteBuffer buf,long time,long seekUs,PowerManager.WakeLock wake)throws Exception{
        int frame=bytes(decoderEncoding)*channels;
        if(frame<=0)return;
        if(time>=0&&time<seekUs){
            long skip=(seekUs-time)*decoderRate/1000000L;
            long trim=Math.min(buf.remaining()/frame,skip)*frame;
            buf.position(buf.position()+(int)trim);
        }
        int aligned=buf.remaining()/frame*frame;
        buf.limit(buf.position()+aligned);
        if(aligned>0)write(buf,wake);
    }
    private void setup(int sampleRate,int count,int enc,PlaybackService.AudioInfo info)throws Exception{
        check();
        if(sampleRate<=0||sampleRate>384000||count<1||count>2||bytes(enc)==0)throw new IOException("PCM driver supports mono/stereo PCM up to 384 kHz");
        if(Build.VERSION.SDK_INT<31&&(enc==AudioFormat.ENCODING_PCM_24BIT_PACKED||enc==AudioFormat.ENCODING_PCM_32BIT))throw new IOException("24/32-bit PCM AudioTrack needs Android 12+");
        decoderRate=sampleRate;decoderEncoding=enc;channels=count;sourceRate=info.rate;sourceBits=info.bits;
        int targetFactor=bitPerfect?1:factor;
        if(targetFactor>1&&((long)sampleRate*targetFactor>384000L)){
            upsampleStatus="Skipped: rate exceeds 384 kHz";targetFactor=1;
        }
        if(targetFactor>1&&bluetooth(requestedDevice)){upsampleStatus="Skipped on Bluetooth";targetFactor=1;}
        if(targetFactor>1&&requestedDevice!=null){
            int[] rates=requestedDevice.getSampleRates();
            boolean found=rates.length==0;
            for(int v:rates)if(v==sampleRate*targetFactor)found=true;
            if(!found){upsampleStatus="Skipped: route does not advertise target rate";targetFactor=1;}
        }
        if(bitPerfect&&factor>1)upsampleStatus="Disabled by bit-perfect mode";
        streamRate=sampleRate*targetFactor;
        streamEncoding=targetFactor>1?AudioFormat.ENCODING_PCM_FLOAT:enc;
        // Format conversion is always disabled for bit-perfect operation.
        if(!bitPerfect&&requestedEncoding!=0){
            if(Build.VERSION.SDK_INT<31&&(requestedEncoding==AudioFormat.ENCODING_PCM_24BIT_PACKED||requestedEncoding==AudioFormat.ENCODING_PCM_32BIT))
                throw new IOException("Selected PCM format requires Android 12+");
            streamEncoding=requestedEncoding;
        }
        if(targetFactor>1){resampler=new Upsampler(targetFactor,count,enc);upsampleStatus=targetFactor+"× windowed-sinc · "+rate(streamRate);}
        int mask=count==1?AudioFormat.CHANNEL_OUT_MONO:AudioFormat.CHANNEL_OUT_STEREO;
        AudioFormat format=new AudioFormat.Builder().setEncoding(streamEncoding).setSampleRate(streamRate).setChannelMask(mask).build();
        boolean exactSource=info.lossless&&info.rate==sampleRate&&info.channels==count&&info.bits>0&&
                enc!=AudioFormat.ENCODING_PCM_FLOAT&&bytes(enc)*8>=info.bits&&targetFactor==1;
        requestMixer(format,exactSource);
        if(Build.VERSION.SDK_INT>=33){
            try{directStatus=AudioManager.getDirectPlaybackSupport(format,attrs)!=AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED?"Supported (capability only)":"Not reported for stream";}catch(Exception e){directStatus="Unavailable";}
        }else if(Build.VERSION.SDK_INT>=29){
            try{directStatus=AudioTrack.isDirectPlaybackSupported(format,attrs)?"Supported (capability only)":"Not reported for stream";}catch(Exception e){directStatus="Unavailable";}
        }else directStatus="Requires Android 10+";
        int min=AudioTrack.getMinBufferSize(streamRate,mask,streamEncoding);
        if(min<=0)throw new IOException("Android cannot open requested PCM format");
        int frameBytes=bytes(streamEncoding)*count;
        int buffer=Math.max(min*2,streamRate*frameBytes/5);
        buffer=(buffer+frameBytes-1)/frameBytes*frameBytes;
        AudioTrack t=new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(buffer)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_NONE).build();
        if(t.getState()!=AudioTrack.STATE_INITIALIZED){t.release();throw new IOException("PCM AudioTrack initialization failed");}
        track=t;
        check();
        streamRate=t.getSampleRate();streamEncoding=t.getAudioFormat();
        if(streamRate!=format.getSampleRate()||streamEncoding!=format.getEncoding())throw new IOException("AudioTrack changed requested format");
        t.setVolume(bitPerfectDeviceId>=0?1f:volume);
        t.addOnRoutingChangedListener(router->{
            if(released)return;
            AudioDeviceInfo route=route();if(route==null)return;
            int id=route.getId();
            if(id!=previousRouteId){previousRouteId=id;listener.routeChanged(this);}
        },main);
    }
    private void requestMixer(AudioFormat format,boolean exactSource) {
        if(!usbRate&&!bitPerfect){mixerStatus="Off";return;}
        if(Build.VERSION.SDK_INT<34){mixerStatus="Android 14+ required for USB mixer preference";return;}
        AudioDeviceInfo device=requestedDevice;
        if(!isUsb(device)){mixerStatus="No active USB DAC route predicted";return;}
        if(bitPerfect&&!exactSource){
            mixerStatus="Bit-perfect unavailable: decoded integer PCM does not match a known lossless source";
            return;
        }
        int behavior=bitPerfect?AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT:AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT;
        synchronized(MIXER_LOCK){
            if(released)return;
            try{
                AudioMixerAttributes best=null;
                for(AudioMixerAttributes candidate:manager.getSupportedMixerAttributes(device)){
                    AudioFormat f=candidate.getFormat();
                    if(candidate.getMixerBehavior()==behavior&&f.getSampleRate()==format.getSampleRate()&&
                            f.getChannelMask()==format.getChannelMask()&&f.getEncoding()==format.getEncoding()){best=candidate;break;}
                }
                if(best==null){mixerStatus=bitPerfect?"No matching bit-perfect USB format":"No matching USB mixer format";return;}
                if(mixerOwner!=null&&mixerOwner!=this)mixerOwner.clearMixerLocked();
                if(manager.setPreferredMixerAttributes(attrs,device,best)){
                    mixerOwner=this;mixerDevice=device;
                    if(bitPerfect)bitPerfectDeviceId=device.getId();
                    mixerStatus=(bitPerfect?"Bit-perfect":"Source-rate")+" USB preference accepted";
                }else mixerStatus="USB preference rejected by Android";
            }catch(Exception|LinkageError e){mixerStatus="USB mixer unavailable";}
        }
    }
    private void clearMixer(){synchronized(MIXER_LOCK){clearMixerLocked();}}
    private void clearMixerLocked(){
        if(mixerOwner==this){
            if(mixerDevice!=null&&Build.VERSION.SDK_INT>=34)try{manager.clearPreferredMixerAttributes(attrs,mixerDevice);}catch(Exception ignored){}
            mixerOwner=null;
        }
        mixerDevice=null;bitPerfectDeviceId=-1;
    }
    private void write(ByteBuffer data,PowerManager.WakeLock wake)throws Exception{
        check();if(!waitPlaying())throw new CancellationException();
        int inputEncoding=decoderEncoding;
        if(resampler!=null){data=resampler.convert(data);inputEncoding=AudioFormat.ENCODING_PCM_FLOAT;}
        writeConverted(data,inputEncoding,wake);
    }
    private void writeConverted(ByteBuffer data,int inputEncoding,PowerManager.WakeLock wake)throws Exception{
        SoundDsp.Config config=sound;
        if(!bitPerfect&&config!=null){
            if(soundProcessor==null&&config.enabled())soundProcessor=new SoundDsp.Processor(streamRate,channels);
            if(soundProcessor!=null&&soundProcessor.needsProcessing(config)){
                if(inputEncoding!=AudioFormat.ENCODING_PCM_FLOAT)data=convertFormat(data,inputEncoding,AudioFormat.ENCODING_PCM_FLOAT);
                data=soundProcessor.process(data,config);inputEncoding=AudioFormat.ENCODING_PCM_FLOAT;
            }
        }
        if(inputEncoding!=streamEncoding)data=convertFormat(data,inputEncoding,streamEncoding);
        if(!data.hasRemaining())return;
        check();if(!waitPlaying())throw new CancellationException();
        if(wake!=null&&!wake.isHeld())wake.acquire();
        AudioTrack t=track;if(t==null)throw new IOException("PCM output closed");
        if(t.getPlayState()!=AudioTrack.PLAYSTATE_PLAYING)t.play();
        int frame=bytes(streamEncoding)*channels;
        int stalled=0;
        while(data.hasRemaining()){
            check();
            int n=t.write(data,data.remaining(),AudioTrack.WRITE_NON_BLOCKING);
            if(n<0)throw new IOException("PCM output write failed: "+n);
            if(n==0){if(++stalled>1000)throw new IOException("PCM output write timed out");Thread.sleep(5);continue;}
            stalled=0;
            if(n%frame!=0)throw new IOException("PCM output returned a partial frame");
            framesWritten+=n/frame;
        }
    }
    /** Conversion for the explicitly selected format only, never in bit-perfect mode. */
    static ByteBuffer convertFormat(ByteBuffer data,int from,int to){
        ByteBuffer in=data.order(ByteOrder.LITTLE_ENDIAN);
        int samples=in.remaining()/bytes(from);
        ByteBuffer out=ByteBuffer.allocateDirect(samples*bytes(to)).order(ByteOrder.LITTLE_ENDIAN);
        for(int i=0;i<samples;i++){
            // Use signed 32-bit fixed point for exact integer widening (no float round trip).
            if(from!=AudioFormat.ENCODING_PCM_FLOAT&&to!=AudioFormat.ENCODING_PCM_FLOAT){
                int v;
                if(from==AudioFormat.ENCODING_PCM_8BIT)v=((in.get()&255)-128)<<24;
                else if(from==AudioFormat.ENCODING_PCM_16BIT)v=in.getShort()<<16;
                else if(from==AudioFormat.ENCODING_PCM_24BIT_PACKED)v=((in.get()&255)|((in.get()&255)<<8)|(in.get()<<16))<<8;
                else v=in.getInt();
                if(to==AudioFormat.ENCODING_PCM_8BIT)out.put((byte)((v>>24)+128));
                else if(to==AudioFormat.ENCODING_PCM_16BIT)out.putShort((short)(v>>16));
                else if(to==AudioFormat.ENCODING_PCM_24BIT_PACKED){v>>=8;out.put((byte)v).put((byte)(v>>8)).put((byte)(v>>16));}
                else out.putInt(v);
            }else{
                double v=Upsampler.sample(in,from);
                if(to==AudioFormat.ENCODING_PCM_FLOAT)out.putFloat((float)v);
                else{
                    long signed=Math.max(Integer.MIN_VALUE,Math.min((long)Integer.MAX_VALUE,Math.round(v*2147483648.0)));
                    int q=(int)signed;
                    if(to==AudioFormat.ENCODING_PCM_8BIT)out.put((byte)((q>>24)+128));
                    else if(to==AudioFormat.ENCODING_PCM_16BIT)out.putShort((short)(q>>16));
                    else if(to==AudioFormat.ENCODING_PCM_24BIT_PACKED){q>>=8;out.put((byte)q).put((byte)(q>>8)).put((byte)(q>>16));}
                    else out.putInt(q);
                }
            }
        }
        out.flip();return out;
    }
    private void drain(PowerManager.WakeLock wake)throws Exception{
        AudioTrack t=track;if(t==null)return;
        if(resampler!=null)writeConverted(resampler.finish(),AudioFormat.ENCODING_PCM_FLOAT,wake);
        long last=-1;int stalled=0;
        while((t.getPlaybackHeadPosition()&0xffffffffL)<framesWritten){
            check();long now=t.getPlaybackHeadPosition()&0xffffffffL;
            if(now!=last){last=now;stalled=0;}else if(++stalled>250)throw new IOException("PCM output stopped responding");
            Thread.sleep(20);
        }
    }
    /** Read standard little-endian integer/float PCM RIFF directly, preserving all source bits. */
    private static final class WavSource implements AutoCloseable{
        final InputStream input;final int rate,channels,encoding,frameBytes;final long frames;
        long remaining;
        WavSource(InputStream in,int r,int ch,int enc,long size){input=in;rate=r;channels=ch;encoding=enc;frameBytes=channels*bytes(enc);frames=size/frameBytes;remaining=frames*frameBytes;}
        static void exact(InputStream in,byte[] data,int len)throws IOException{
            int at=0;while(at<len){if(Thread.currentThread().isInterrupted())throw new IOException("Cancelled");int n=in.read(data,at,len-at);if(n<0)throw new EOFException("Truncated WAV");if(n==0)continue;at+=n;}
        }
        static void skip(InputStream in,long n)throws IOException{
            while(n>0){if(Thread.currentThread().isInterrupted())throw new IOException("Cancelled");long s=in.skip(n);if(s<=0){if(in.read()<0)throw new EOFException("Truncated WAV");s=1;}n-=s;}
        }
        static int u(byte[] b,int p){return b[p]&255;}
        static int s16(byte[] b,int p){return u(b,p)|(u(b,p+1)<<8);}
        static long u32(byte[] b,int p){return (long)u(b,p)|((long)u(b,p+1)<<8)|((long)u(b,p+2)<<16)|((long)u(b,p+3)<<24);}
        static String tag(byte[] b,int p){return new String(b,p,4,java.nio.charset.StandardCharsets.US_ASCII);}
        static WavSource open(Context c,Uri uri)throws IOException{
            InputStream raw=c.getContentResolver().openInputStream(uri);
            if(raw==null)throw new IOException("WAV unavailable");
            InputStream in=new BufferedInputStream(raw,32768);
            try{
                byte[] head=new byte[12];exact(in,head,12);
                if(!tag(head,0).equals("RIFF")||!tag(head,8).equals("WAVE"))throw new IOException("Unsupported WAV container");
                int r=0,ch=0,enc=0,align=0;
                byte[] chunk=new byte[8];
                while(true){
                    exact(in,chunk,8);String id=tag(chunk,0);long length=u32(chunk,4);
                    if(id.equals("fmt ")){
                        if(length<16||length>65536)throw new IOException("Invalid WAV format");
                        byte[] f=new byte[(int)length];exact(in,f,f.length);
                        int format=s16(f,0),bits=s16(f,14);
                        if(format==0xfffe&&f.length>=40)format=s16(f,24);
                        ch=s16(f,2);r=(int)u32(f,4);align=s16(f,12);
                        if(format==1){enc=bits==8?AudioFormat.ENCODING_PCM_8BIT:bits==16?AudioFormat.ENCODING_PCM_16BIT:bits==24?AudioFormat.ENCODING_PCM_24BIT_PACKED:bits==32?AudioFormat.ENCODING_PCM_32BIT:0;}
                        else if(format==3&&bits==32)enc=AudioFormat.ENCODING_PCM_FLOAT;
                        if((length&1)!=0)skip(in,1);
                    }else if(id.equals("data")){
                        if(r<=0||ch<1||ch>2||enc==0||align!=ch*bytes(enc))throw new IOException("Unsupported WAV PCM layout");
                        return new WavSource(in,r,ch,enc,length);
                    }else skip(in,length+(length&1));
                }
            }catch(Exception e){in.close();if(e instanceof IOException)throw (IOException)e;throw new IOException("Invalid WAV",e);}
        }
        int duration(){return (int)Math.min(Integer.MAX_VALUE,frames*1000L/rate);}
        void seek(long frame)throws IOException{long size=frame*frameBytes;skip(input,size);remaining-=size;}
        int read(byte[] buf)throws IOException{
            int n=(int)Math.min(remaining,buf.length);if(n<=0)return 0;exact(input,buf,n);remaining-=n;return n;
        }
        public void close()throws IOException{input.close();}
    }
    /** Integer-ratio, streaming Blackman-windowed sinc interpolator. Float output, no claim of added resolution. */
    static final class Upsampler {
        private static final int TAPS=24;
        final int factor,channels,encoding;
        final float[][] history;
        final double[][] coefficients;
        int slot=-1, skipFrames;
        Upsampler(int factor,int channels,int encoding){
            this.factor=factor;this.channels=channels;this.encoding=encoding;
            history=new float[channels][TAPS];coefficients=new double[factor][TAPS];
            skipFrames=(TAPS/2)*factor;
            double delay=TAPS/2.0;
            for(int phase=0;phase<factor;phase++){
                double total=0;
                for(int k=0;k<TAPS;k++){
                    double x=k-delay+(double)phase/factor;
                    double sinc=Math.abs(x)<1e-9?1:Math.sin(Math.PI*x)/(Math.PI*x);
                    double w=Math.abs(x)>=delay?0:0.42+0.5*Math.cos(Math.PI*x/delay)+0.08*Math.cos(2*Math.PI*x/delay);
                    coefficients[phase][k]=sinc*w;total+=coefficients[phase][k];
                }
                for(int k=0;k<TAPS;k++)coefficients[phase][k]/=total;
            }
        }
        ByteBuffer convert(ByteBuffer data){
            ByteBuffer in=data.order(ByteOrder.LITTLE_ENDIAN);
            int frames=in.remaining()/(channels*bytes(encoding));
            ByteBuffer out=ByteBuffer.allocateDirect(frames*factor*channels*4).order(ByteOrder.LITTLE_ENDIAN);
            for(int n=0;n<frames;n++){
                slot=(slot+1)%TAPS;
                for(int c=0;c<channels;c++)history[c][slot]=sample(in,encoding);
                for(int phase=0;phase<factor;phase++){
                    if(skipFrames>0){skipFrames--;continue;}
                    for(int c=0;c<channels;c++){
                        double value=0;
                        for(int k=0;k<TAPS;k++)value+=history[c][(slot-k+TAPS)%TAPS]*coefficients[phase][k];
                        out.putFloat((float)Math.max(-1.0,Math.min(1.0,value)));
                    }
                }
            }
            out.flip();return out;
        }
        ByteBuffer finish(){
            ByteBuffer zero=ByteBuffer.allocate((TAPS/2)*channels*bytes(encoding));
            if(encoding==AudioFormat.ENCODING_PCM_8BIT)while(zero.hasRemaining())zero.put((byte)128);
            zero.position(0);
            return convert(zero);
        }
        private static float sample(ByteBuffer b,int e){
            if(e==AudioFormat.ENCODING_PCM_8BIT)return ((b.get()&255)-128)/128f;
            if(e==AudioFormat.ENCODING_PCM_16BIT)return b.getShort()/32768f;
            if(e==AudioFormat.ENCODING_PCM_24BIT_PACKED){int v=(b.get()&255)|((b.get()&255)<<8)|(b.get()<<16);return v/8388608f;}
            if(e==AudioFormat.ENCODING_PCM_32BIT)return b.getInt()/2147483648f;
            float v=b.getFloat();return Float.isNaN(v)||Float.isInfinite(v)?0f:v;
        }
    }
}
