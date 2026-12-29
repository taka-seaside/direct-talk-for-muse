package jp.seaside.pibridge;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Runs the real Java playback implementation with synthetic output and time. */
public final class V44AudioTests {
    private static int count;
    private static void check(boolean value){if(!value)throw new AssertionError();}
    private static void test(String name,Runnable body){body.run();count++;System.out.println("PASS v44 "+name);}
    private static byte[] pcm(int level){byte[] p=new byte[1920];for(int i=0;i<p.length;i+=2){p[i]=(byte)level;p[i+1]=(byte)(level>>8);}return p;}
    private static final class Time implements CallAudio.Clock {
        long value;public long now(){return value;}public void pause(long ms){value+=ms;}
    }
    private static final class Out implements CallAudio.Output {
        long written,position;int limit=1920,flushes;float gain=1.0f;
        final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        public int write(byte[] p,int offset,int length){int n=Math.min(limit,length);bytes.write(p,offset,n);written+=n/2;return n;}
        public long head(){return position;}
        public void flush(){flushes++;written=position=0;}
        public void volume(float value){gain=value;}
    }
    private static final class Fixture {
        final Time time=new Time();final Out output=new Out();
        final CallAudio audio=new CallAudio(output,time,pcm(300),pcm(300),true);
        Fixture(){audio.startCue();for(int i=0;i<500;i+=5){audio.playbackStep();time.value+=5;output.position=Math.min(output.written,output.position+120);}check(!audio.localGated());output.bytes.reset();}
    }
    public static void main(String[] args){
        test("duck and restore preserve queued output gating and unscaled echo RMS",()->{
            Fixture f=new Fixture();byte[] p=pcm(10000);f.audio.receive(p);f.time.value+=300;check(f.audio.playbackStep());
            long queued=f.audio.queuedPlaybackMs(),written=f.output.written;int flushes=f.output.flushes;
            check(queued>0&&f.audio.localGated());f.audio.setPlaybackDucked(true);
            check(f.output.gain==0.2f&&f.audio.queuedPlaybackMs()==queued&&f.audio.localGated());
            check(f.output.written==written&&f.output.flushes==flushes&&f.audio.playbackRms()==10000);
            f.audio.setPlaybackDucked(false);check(f.output.gain==1.0f&&f.output.flushes==flushes);
            check(Arrays.equals(f.output.bytes.toByteArray(),p));
        });
        test("duck changes during partial writes neither lose nor modify PCM",()->{
            Fixture f=new Fixture();byte[] p=pcm(8000);f.output.limit=480;f.audio.receive(p);f.time.value+=300;
            check(f.audio.playbackStep());f.audio.setPlaybackDucked(true);check(f.audio.playbackStep());
            f.audio.setPlaybackDucked(false);check(f.audio.playbackStep());check(f.audio.playbackStep());
            check(Arrays.equals(f.output.bytes.toByteArray(),p));check(f.output.gain==1.0f&&f.audio.playbackRms()==8000);
        });
        System.out.println("PASS: "+count+" v0.44 Java checks.");
    }
}
