package jp.seaside.pibridge;

import java.lang.reflect.Field;
import java.util.Arrays;

/** Actual Java playback path and peak hold, with synthetic output and time only. */
public final class V08AudioTests {
    private static int count;
    private static void check(boolean value){if(!value)throw new AssertionError();}
    private static void test(String name,Runnable body){body.run();count++;System.out.println("PASS v08 "+name);}
    private static byte[] pcm(int level){byte[] p=new byte[1920];for(int i=0;i<p.length;i+=2){p[i]=(byte)level;p[i+1]=(byte)(level>>8);}return p;}
    private static final class Time implements CallAudio.Clock {
        long value;public long now(){return value;}public void pause(long ms){value+=ms;}
    }
    private static final class Out implements CallAudio.Output {
        long written,position;int limit=1920;
        public int write(byte[] p,int offset,int length){int n=Math.min(limit,length);written+=n/2;return n;}
        public long head(){return position;}
        public void flush(){written=position=0;}
    }
    private static final class Fixture {
        final Time time=new Time();final Out output=new Out();
        final CallAudio audio=new CallAudio(output,time,pcm(300),pcm(300),true);
        Fixture(){audio.startCue();tick(500);check(!audio.localGated());}
        void tick(int ms){for(int i=0;i<ms;i+=5){audio.playbackStep();time.value+=5;output.position=Math.min(output.written,output.position+120);}}
        void route(boolean bt){try{Field f=CallAudio.class.getDeclaredField("bt");f.setAccessible(true);f.setBoolean(audio,bt);}catch(Exception e){throw new AssertionError(e);}}
        void write(byte[] p){audio.receive(p);time.value+=300;check(audio.playbackStep());}
    }
    public static void main(String[] args){
        test("peak holds loud frame across silence then expires at body 400ms",()->{
            AudioCore.PlaybackRms r=new AudioCore.PlaybackRms();byte[] p=pcm(10000);
            r.wrote(p,0,p.length,0);r.wrote(new byte[1920],0,1920,40);
            check(r.value(399,false)==10000);check(r.value(400,false)==0);
        });
        test("Bluetooth peak lasts 600ms including delayed echo window",()->{
            AudioCore.PlaybackRms r=new AudioCore.PlaybackRms();byte[] p=pcm(10000);
            r.wrote(p,0,p.length,0);r.wrote(new byte[1920],0,1920,40);
            check(r.value(599,true)==10000);check(r.value(600,true)==0);
        });
        test("same millisecond partial writes retain maximum and ring wraps safely",()->{
            AudioCore.PlaybackRms r=new AudioCore.PlaybackRms();byte[] p=pcm(10000);
            r.wrote(p,0,2,10);r.wrote(pcm(1000),0,2,10);check(r.value(10,true)==10000);
            for(int t=11;t<=1212;t++)r.wrote(pcm(1000),0,2,t);
            check(r.value(1212,true)==1000);check(r.value(1812,true)==0);
        });
        test("PCM RMS signed scaling offset and explicit clear",()->{
            AudioCore.PlaybackRms r=new AudioCore.PlaybackRms();byte[] p={0,0,16,39,16,(byte)0xD9}; // +10000,-9968
            r.wrote(p,2,2,0);check(r.value(0,false)==10000);
            r.clear();check(r.value(0,true)==0);
            r.wrote(pcm(-32768),0,1920,0);check(r.value(0,true)==32767);
            r.clear();r.wrote(pcm(-10000),0,1920,0);check(r.value(0,true)==10000);
        });
        test("actual engine uses written remote PCM only and flush clears RMS and gate",()->{
            Fixture f=new Fixture();f.audio.receive(pcm(10000));check(f.audio.playbackRms()==0);
            f.time.value+=300;check(f.audio.playbackStep());check(f.audio.playbackRms()==10000);check(f.audio.localGated());
            f.audio.flush();check(f.audio.playbackRms()==0);check(f.audio.queuedPlaybackMs()==0);check(!f.audio.audible());check(!f.audio.localGated());
        });
        test("actual engine loud then silent writes do not collapse held RMS",()->{
            Fixture f=new Fixture();f.write(pcm(10000));long loudAt=f.time.value;
            f.output.position=f.output.written;f.write(new byte[1920]);check(f.audio.playbackRms()==10000);
            f.time.value=loudAt+399;check(f.audio.playbackRms()==10000);
            f.time.value=loudAt+400;check(f.audio.playbackRms()==0);
        });
        test("actual engine chooses Bluetooth peak window with visible route",()->{
            Fixture f=new Fixture();f.route(true);check(f.audio.bluetoothRoute());f.write(pcm(10000));long at=f.time.value;
            f.time.value=at+500;check(f.audio.playbackRms()==10000);
            f.route(false);check(!f.audio.bluetoothRoute());check(f.audio.playbackRms()==0);
        });
        test("cue playback excluded from RMS before and after remote flush",()->{
            Fixture f=new Fixture();check(f.audio.playbackRms()==0);
            f.write(pcm(10000));check(f.audio.playbackRms()==10000);
            f.audio.flush();check(f.audio.playbackRms()==0);f.audio.endCue();check(f.audio.playbackRms()==0);
        });
        test("remote-only flush opens capture immediately for preroll current check",()->{
            Fixture f=new Fixture();f.write(pcm(10000));check(f.audio.localGated());f.audio.flush();check(!f.audio.localGated());
            f.audio.captureFrame(pcm(2000),f.time.value);check(!f.audio.localGated());
        });
        // Removed THINK-only interrupted-cue tail case in v0.11. START flush/tail remains in CallAudioCueTests.
        test("partial output contributes only samples actually accepted",()->{
            Fixture f=new Fixture();f.output.limit=2;byte[] p=pcm(0);p[0]=16;p[1]=39;
            f.write(p);check(f.audio.playbackRms()==10000);f.time.value+=400;
            check(f.audio.playbackStep());check(f.audio.playbackRms()==0);
        });
        test("effect diagnostics expose numeric API enablement states",()->{
            Fixture f=new Fixture();check(Arrays.asList(f.audio.counters().split(" ")).containsAll(Arrays.asList("aec=0","ns=0","agc=0")));
            check(f.audio.diagnostic().contains("aec=0 ns=0 agc=0"));
        });
        System.out.println("v0.8 audio checks: "+count+" passed; synthetic data only.");
    }
}
