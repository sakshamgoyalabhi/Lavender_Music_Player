package com.saksham.haze;

import android.os.Build;
import android.content.SharedPreferences;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/** App-owned PCM equalization. No proprietary device effects or vendor APIs. */
final class SoundDsp {
    static final int EQ=0, PEQ=1, TONE=2;
    static final int[] EQ_HZ={31,62,125,250,500,1000,2000,4000,8000,16000};
    static final String[] TONE_NAMES={"Warmth","Bass body","Vocal presence","Clarity","Air"};
    // Extra effects belong to the graphic EQ on every device, not the HiBy-only controls.
    static final int BASS=0,TREBLE=1,VOCAL=2,HARSHNESS=3,LOUDNESS=4,WIDTH=5,CROSSFEED=6,BALANCE=7,COMPRESS=8,ROOM=9;
    static final double[] EXTRA_DEFAULT={0,0,0,0,0,100,0,0,0,0};
    static final String[] PRESET_NAMES={"Flat","Bass boost","Treble boost","Vocal","Balanced","Jazz","Rock","Pop","Classical","Acoustic","Electronic","Hip-hop","Podcast","Relaxed"};
    static final double[][] PRESET_CURVES={
            {0,0,0,0,0,0,0,0,0,0},
            {5,5,3,1,0,0,0,0,0,0},
            {0,0,0,0,0,0,1,3,4,3},
            {-2,-1,0,1,3,4,3,1,0,-1},
            {1,1,0,0,0,0,0,0,1,1},
            {2,2,1,0,1,2,1,0,1,2},
            {3,3,1,-1,-2,0,2,3,3,2},
            {-1,1,2,3,2,0,-1,1,2,1},
            {2,1,0,0,0,0,-1,1,2,3},
            {1,1,2,1,0,1,2,1,1,0},
            {4,4,2,0,-1,0,1,3,3,2},
            {5,4,2,0,-1,0,2,1,1,0},
            {-5,-3,-1,1,2,3,3,1,-2,-3},
            {1,1,1,1,0,0,-1,-2,-2,-1}
    };
    static boolean isHiBy(){return isHiBy(Build.MANUFACTURER,Build.BRAND,Build.MODEL,Build.PRODUCT,Build.DEVICE);}
    static boolean isHiBy(String... fields){
        for(String field:fields)if(field!=null&&field.toLowerCase(Locale.ROOT).contains("hiby"))return true;
        return false;
    }
    static double clamp(double v,double lo,double hi){return Double.isFinite(v)?Math.max(lo,Math.min(hi,v)):lo;}

    static final class Config {
        final boolean[] on=new boolean[3];
        final double[] eq=new double[10], freq={60,250,1000,4000,12000},
                gain=new double[5], q={1,1,1,1,1}, tone=new double[5];
        final double[] extra=EXTRA_DEFAULT.clone();
        final int[] type=new int[5]; // 0: bell, 1: low shelf, 2: high shelf
        double preamp=0;
        Config copy(){
            Config c=new Config();
            System.arraycopy(on,0,c.on,0,3);
            System.arraycopy(eq,0,c.eq,0,10);
            System.arraycopy(freq,0,c.freq,0,5);System.arraycopy(gain,0,c.gain,0,5);
            System.arraycopy(q,0,c.q,0,5);System.arraycopy(type,0,c.type,0,5);
            System.arraycopy(tone,0,c.tone,0,5);System.arraycopy(extra,0,c.extra,0,extra.length);
            c.preamp=preamp;return c;
        }
        boolean enabled(){return on[EQ]||on[PEQ]||on[TONE];}
        boolean extraActive(){
            if(!on[EQ])return false;
            for(int i=0;i<extra.length;i++)if(Math.abs(extra[i]-EXTRA_DEFAULT[i])>.0001)return true;
            return false;
        }
        int extraCount(){
            int n=0;for(int i=0;i<extra.length;i++)if(Math.abs(extra[i]-EXTRA_DEFAULT[i])>.0001)n++;return n;
        }
        void resetExtra(){System.arraycopy(EXTRA_DEFAULT,0,extra,0,extra.length);}
        void preset(int index){if(index>=0&&index<PRESET_CURVES.length)System.arraycopy(PRESET_CURVES[index],0,eq,0,eq.length);}
        String presetName(){
            for(int i=0;i<PRESET_CURVES.length;i++)if(java.util.Arrays.equals(eq,PRESET_CURVES[i]))return PRESET_NAMES[i];
            return "Custom";
        }
        void sanitize(boolean hiby,boolean bitPerfect){
            if(!hiby){on[PEQ]=false;on[TONE]=false;}
            if(bitPerfect)for(int i=0;i<3;i++)on[i]=false;
            for(int i=0;i<eq.length;i++)eq[i]=clamp(eq[i],-12,12);
            for(int i=0;i<5;i++){
                freq[i]=clamp(freq[i],20,20000);gain[i]=clamp(gain[i],-12,12);
                q[i]=clamp(q[i],.2,10);tone[i]=clamp(tone[i],-6,6);
                type[i]=Math.max(0,Math.min(2,type[i]));
            }
            for(int i=BASS;i<=LOUDNESS;i++)extra[i]=clamp(extra[i],0,i==BASS||i==TREBLE?9:6);
            extra[WIDTH]=clamp(extra[WIDTH],0,150);
            extra[CROSSFEED]=clamp(extra[CROSSFEED],0,40);
            extra[BALANCE]=clamp(extra[BALANCE],-100,100);
            extra[COMPRESS]=clamp(extra[COMPRESS],0,100);
            extra[ROOM]=clamp(extra[ROOM],0,35);
            preamp=clamp(preamp,-24,0);
        }
        void reset(int mode){
            if(mode==EQ){java.util.Arrays.fill(eq,0);resetExtra();}
            else if(mode==PEQ){Config defaults=new Config();System.arraycopy(defaults.freq,0,freq,0,5);java.util.Arrays.fill(gain,0);java.util.Arrays.fill(q,1);java.util.Arrays.fill(type,0);}
            else java.util.Arrays.fill(tone,0);
        }
        private static JSONArray array(double[] a){JSONArray j=new JSONArray();for(double d:a)try{j.put(d);}catch(Exception ignored){}return j;}
        private static void read(JSONObject j,String key,double[] a){JSONArray r=j.optJSONArray(key);if(r!=null)for(int i=0;i<a.length;i++)a[i]=r.optDouble(i,a[i]);}
        static Config load(SharedPreferences p,boolean hiby,boolean bitPerfect){
            Config c=new Config();
            try{
                JSONObject j=new JSONObject(p.getString("sound_dsp_v1","{}"));
                JSONArray on=j.optJSONArray("on"),type=j.optJSONArray("type");
                if(on!=null)for(int i=0;i<3;i++)c.on[i]=on.optBoolean(i,false);
                if(type!=null)for(int i=0;i<5;i++)c.type[i]=type.optInt(i,0);
                read(j,"eq",c.eq);read(j,"freq",c.freq);read(j,"gain",c.gain);
                read(j,"q",c.q);read(j,"tone",c.tone);read(j,"extra",c.extra);c.preamp=j.optDouble("preamp",0);
            }catch(Exception ignored){}
            c.sanitize(hiby,bitPerfect);return c;
        }
        void save(SharedPreferences p){
            try{
                JSONObject j=new JSONObject();JSONArray enabled=new JSONArray(),types=new JSONArray();
                for(boolean b:on)enabled.put(b);for(int t:type)types.put(t);
                j.put("on",enabled).put("type",types).put("eq",array(eq)).put("freq",array(freq))
                        .put("gain",array(gain)).put("q",array(q)).put("tone",array(tone)).put("extra",array(extra)).put("preamp",preamp);
                p.edit().putString("sound_dsp_v1",j.toString()).apply();
            }catch(Exception ignored){}
        }
        double graphicGain(double hz){
            if(hz<=EQ_HZ[0])return eq[0];
            for(int i=1;i<EQ_HZ.length;i++)if(hz<=EQ_HZ[i]){
                double f=Math.log(hz/EQ_HZ[i-1])/Math.log((double)EQ_HZ[i]/EQ_HZ[i-1]);
                return eq[i-1]+f*(eq[i]-eq[i-1]);
            }
            return eq[eq.length-1];
        }
    }

    private static final class Filter {
        final double b0,b1,b2,a1,a2;
        final double[] z1,z2;
        Filter(int rate,int channels,double hz,double db,double q,int kind){
            double w=2*Math.PI*hz/rate, c=Math.cos(w),s=Math.sin(w),a=Math.pow(10,db/40.0);
            double p0,p1,p2,d0,d1,d2;
            if(kind==0){
                double alpha=s/(2*q);
                p0=1+alpha*a;p1=-2*c;p2=1-alpha*a;
                d0=1+alpha/a;d1=-2*c;d2=1-alpha/a;
            }else{
                // RBJ shelf with fixed, monotonic slope (S = 1).
                double beta=Math.sqrt(2*a)*s, plus=a+1, minus=a-1;
                if(kind==1){
                    p0=a*(plus-minus*c+beta);p1=2*a*(minus-plus*c);p2=a*(plus-minus*c-beta);
                    d0=plus+minus*c+beta;d1=-2*(minus+plus*c);d2=plus+minus*c-beta;
                }else{
                    p0=a*(plus+minus*c+beta);p1=-2*a*(minus+plus*c);p2=a*(plus+minus*c-beta);
                    d0=plus-minus*c+beta;d1=2*(minus-plus*c);d2=plus-minus*c-beta;
                }
            }
            b0=p0/d0;b1=p1/d0;b2=p2/d0;a1=d1/d0;a2=d2/d0;
            z1=new double[channels];z2=new double[channels];
        }
        double run(double x,int c){
            double y=b0*x+z1[c];
            z1[c]=b1*x-a1*y+z2[c];z2[c]=b2*x-a2*y;return y;
        }
        double response(double w){
            double c=Math.cos(w),s=Math.sin(w),c2=Math.cos(2*w),s2=Math.sin(2*w);
            double re=b0+b1*c+b2*c2,im=-b1*s-b2*s2;
            double dr=1+a1*c+a2*c2,di=-a1*s-a2*s2;
            return Math.sqrt((re*re+im*im)/Math.max(1e-30,dr*dr+di*di));
        }
    }
    static final class Processor {
        private final int rate,channels;
        private final ArrayList<Filter> filters=new ArrayList<>();
        private Config last;
        private double scale=1,headroom=1,width=1,crossfeed=0,balance=0,room=0,compression=0;
        private double crossL,crossR,env,compressGain=1,compressTarget=1;
        private final double crossAlpha,attack,release,gainAttack,gainRelease;
        private double threshold=1,ratio=1;
        private int gainTick=0,roomIndex=0,roomFrames=0;
        private float[] roomDelay;
        private ByteBuffer output;
        Processor(int rate,int channels){
            this.rate=rate;this.channels=channels;
            crossAlpha=1-Math.exp(-2*Math.PI*700/rate);
            attack=Math.exp(-1.0/(.004*rate));release=Math.exp(-1.0/(.12*rate));
            gainAttack=Math.exp(-1.0/(.003*rate));gainRelease=Math.exp(-1.0/(.1*rate));
        }
        private void add(double hz,double db,double q,int kind){
            if(Math.abs(db)<.0001||hz>=rate*.48||hz<=0)return;
            filters.add(new Filter(rate,channels,hz,db,q,kind));
        }
        private void configure(Config c){
            // Reuse state when coefficients have not changed (e.g. spatial-only edits).
            ArrayList<Filter> old=new ArrayList<>(filters);
            last=c;filters.clear();scale=1;
            double priorCross=crossfeed,priorRoom=room,priorCompression=compression;
            width=1;crossfeed=balance=room=compression=0;
            if(c.on[EQ]){
                for(int i=0;i<EQ_HZ.length;i++)add(EQ_HZ[i],c.eq[i],1.4,0);
                double[] e=c.extra;
                add(105,e[BASS],.7,1);
                add(6500,e[TREBLE],.7,2);
                add(1700,e[VOCAL],.85,0);
                add(6500,-e[HARSHNESS],1.6,0);
                add(120,e[LOUDNESS],.7,1);add(8000,e[LOUDNESS]*.65,.7,2);
                if(channels==2){
                    width=e[WIDTH]/100.0;crossfeed=e[CROSSFEED]/100.0;balance=e[BALANCE]/100.0;
                }
                room=e[ROOM]/100.0;compression=e[COMPRESS]/100.0;
            }
            if(c.on[PEQ])for(int i=0;i<5;i++)add(c.freq[i],c.gain[i],c.q[i],c.type[i]);
            if(c.on[TONE]){
                add(300,c.tone[0],.75,1);add(90,c.tone[1],.8,0);
                add(1700,c.tone[2],.9,0);add(4000,c.tone[3],1,0);
                add(9500,c.tone[4],.7,2);
            }
            boolean sameCascade=filters.size()==old.size();
            for(int i=0;i<filters.size()&&i<old.size();i++){
                Filter f=filters.get(i),o=old.get(i);
                if(f.b0==o.b0&&f.b1==o.b1&&f.b2==o.b2&&f.a1==o.a1&&f.a2==o.a2){
                    System.arraycopy(o.z1,0,f.z1,0,channels);System.arraycopy(o.z2,0,f.z2,0,channels);
                }else sameCascade=false;
            }
            if(crossfeed==0||priorCross==0)crossL=crossR=0;
            if(room>0&&(priorRoom==0||roomDelay==null)){
                roomFrames=Math.max(2,(int)(rate*.055)+1);
                roomDelay=new float[roomFrames*channels];roomIndex=0;
            }else if(room==0){roomDelay=null;roomIndex=0;}
            if(compression==0||priorCompression==0){env=0;compressGain=compressTarget=1;gainTick=0;}
            threshold=Math.pow(10,(-6-18*compression)/20.0);ratio=1+3*compression;
            if(!c.enabled()){headroom=1;return;}
            if(filters.isEmpty()){headroom=1;scale=Math.pow(10,c.preamp/20.0);return;}
            // Spatial or dynamics changes do not require re-scanning the EQ response.
            if(sameCascade){scale=Math.pow(10,c.preamp/20.0)*headroom;return;}
            double peak=1;
            // Estimate the complete cascaded frequency response for boost headroom.
            for(int i=0;i<=1024;i++){
                double hz=10*Math.pow(Math.max(1,rate*.499/10.0),i/1024.0);
                double w=2*Math.PI*hz/rate,g=1;
                for(Filter f:filters)g*=f.response(w);
                peak=Math.max(peak,g);
            }
            headroom=1/(peak>1.00001?peak*1.06:1);
            scale=Math.pow(10,c.preamp/20.0)*headroom;
        }
        boolean needsProcessing(Config c){
            if(c!=last)configure(c);
            return !filters.isEmpty()||scale<.999999||width!=1||crossfeed!=0||balance!=0||room!=0||compression!=0;
        }
        private double filtered(double x,int channel){
            if(!Double.isFinite(x))x=0;
            x*=scale;
            for(int i=0,n=filters.size();i<n;i++)x=filters.get(i).run(x,channel);
            return Double.isFinite(x)?x:0;
        }
        private float limited(double x){return (float)(Double.isFinite(x)?Math.max(-1,Math.min(1,x)):0);}
        private double delayed(int channel,double seconds){
            int offset=Math.max(1,(int)(seconds*rate));
            return roomDelay[((roomIndex+roomFrames-offset)%roomFrames)*channels+channel];
        }
        private double compressionGain(double peak){
            if(compression==0)return 1;
            double coeff=peak>env?attack:release;
            env=coeff*env+(1-coeff)*peak;
            if(gainTick++%16==0)compressTarget=env>threshold?
                    Math.pow(env/threshold,1.0/ratio-1):1;
            double smooth=compressTarget<compressGain?gainAttack:gainRelease;
            compressGain=smooth*compressGain+(1-smooth)*compressTarget;
            return compressGain;
        }
        ByteBuffer process(ByteBuffer floats,Config c){
            if(!needsProcessing(c))return floats;
            int bytes=floats.remaining()/(channels*4)*(channels*4);
            if(output==null||output.capacity()<bytes)output=ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
            output.clear();floats.order(ByteOrder.LITTLE_ENDIAN);
            while(floats.remaining()>=channels*4){
                double l=filtered(floats.getFloat(),0),r=channels==2?filtered(floats.getFloat(),1):l;
                if(channels==2){
                    if(width!=1){
                        double mid=(l+r)*.5,side=(l-r)*.5*width,norm=Math.max(1,width);
                        l=(mid+side)/norm;r=(mid-side)/norm;
                    }
                    if(crossfeed!=0){
                        crossL+=crossAlpha*(l-crossL);crossR+=crossAlpha*(r-crossR);
                        l=l*(1-crossfeed)+crossR*crossfeed;r=r*(1-crossfeed)+crossL*crossfeed;
                    }
                }
                if(room>0&&roomDelay!=null){
                    // Short, non-feedback early reflections: deliberately no synthetic reverb tail.
                    double a=delayed(0,.017)*.5+delayed(channels==2?1:0,.029)*.3+delayed(0,.041)*.2;
                    double b=channels==2?delayed(1,.019)*.5+delayed(0,.031)*.3+delayed(1,.047)*.2:a;
                    roomDelay[roomIndex*channels]=limited(l);
                    if(channels==2)roomDelay[roomIndex*channels+1]=limited(r);
                    if(++roomIndex==roomFrames)roomIndex=0;
                    l=l*(1-room)+a*room;r=r*(1-room)+b*room;
                }
                double reduced=compressionGain(Math.max(Math.abs(l),Math.abs(r)));
                l*=reduced;r*=reduced;
                // Balance attenuates one channel, never digitally boosts the other.
                if(channels==2){if(balance>0)l*=1-balance;else if(balance<0)r*=1+balance;}
                output.putFloat(limited(l));if(channels==2)output.putFloat(limited(r));
            }
            output.flip();return output;
        }
    }
}
