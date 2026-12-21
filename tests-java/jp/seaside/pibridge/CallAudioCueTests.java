package jp.seaside.pibridge;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Exact CallAudio playback engine, synthetic PCM and clock; no Android runtime or audio devices. */
public final class CallAudioCueTests {
    private static int count;
    private static void check(boolean value){if(!value)throw new AssertionError();}
    private static void test(String name,Runnable body){body.run();count++;System.out.println("PASS "+name);}
    private static byte[] pcm(int length){byte[] b=new byte[length];for(int i=0;i<length;i+=2){b[i]=44;b[i+1]=1;}return b;}
    private static byte[] startBytes(int length){byte[] b=new byte[11520+length];System.arraycopy(pcm(length),0,b,11520,length);return b;}
    private static final class Time implements CallAudio.Clock {
        long value=100;Out out;
        public long now(){return value;}
        public void pause(long ms){advance(ms);}
        void advance(long ms){value+=ms;if(out!=null)out.advance(ms);}
    }
    private static final class Out implements CallAudio.Output {
        long position,written;int flushes,limit=Integer.MAX_VALUE,underrunCount;boolean zero,fail,stall;
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        public int write(byte[] b,int offset,int length){if(fail)return -1;if(zero)return 0;int n=Math.min(limit,length);bytes.write(b,offset,n);written+=n/2;return n;}
        public long head(){return position;}
        public int underruns(){return underrunCount;}
        public void flush(){flushes++;written=position=0;}
        void advance(long ms){if(!stall)position=Math.min(written,position+ms*24);}
    }
    private static final class Fixture {
        final Time time=new Time();final Out output=new Out();final CallAudio audio;
        Fixture(){this(pcm(60000),pcm(60000),true);}
        Fixture(byte[] start,byte[] end,boolean enabled){time.out=output;audio=new CallAudio(output,time,start,end,enabled);}
        void tick(long ms){for(long i=0;i<ms;i+=5){audio.playbackStep();time.advance(Math.min(5,ms-i));}}
        void ready(){audio.startCue();tick(1900);check(!audio.startCueBlocked());}
        boolean counter(String label,long value){return Arrays.asList(audio.counters().split(" ")).contains(label+"="+value);}
    }
    public static void main(String[] args){
        test("cue actual engine excludes audible and queued but blocks capture",()->{
            Fixture f=new Fixture();f.audio.startCue();f.tick(100);
            check(!f.audio.audible());check(f.audio.queuedPlaybackMs()==0);check(f.audio.localGated());check(f.audio.startCueBlocked());
        });
        test("cue START duplicate ignored and complete PCM preserved",()->{
            Fixture f=new Fixture();f.audio.startCue();f.audio.startCue();f.tick(1900);
            check(f.counter("cueStart",1));check(Arrays.equals(f.output.bytes.toByteArray(),startBytes(60000)));
        });
        test("cue START tail opens capture without activity",()->{
            Fixture f=new Fixture();f.audio.startCue();f.tick(1540);check(f.audio.localGated());
            f.tick(300);check(!f.audio.localGated());check(!f.audio.audible());check(f.audio.queuedPlaybackMs()==0);
        });
        test("cue Bluetooth capture tail remains 290ms after playback",()->{
            Fixture f=new Fixture();
            try {java.lang.reflect.Field field=CallAudio.class.getDeclaredField("bt");field.setAccessible(true);field.setBoolean(f.audio,true);}catch(Exception e){throw new AssertionError(e);}
            f.audio.startCue();f.tick(1690);check(f.audio.localGated());check(f.audio.startCueBlocked());f.tick(150);check(!f.audio.localGated());
        });
        test("cue arbitrary even PCM supports final partial chunk",()->{
            Fixture f=new Fixture(pcm(3842),pcm(2),true);f.audio.startCue();f.tick(800);
            check(Arrays.equals(f.output.bytes.toByteArray(),startBytes(3842)));check(f.counter("cueStart",1));
            f.audio.endCue();check(f.counter("cueEnd",1));
        });
        test("cue START queued deadline expires before any write",()->{
            Fixture f=new Fixture();f.output.zero=true;f.audio.startCue();f.tick(2005);
            check(f.counter("cueStart",0));check(!f.audio.localGated());check(!f.audio.startCueBlocked());
        });
        test("cue completion deadline starts at first write after delayed start",()->{
            Fixture f=new Fixture();f.output.zero=true;f.audio.startCue();f.tick(1800);f.output.zero=false;f.tick(1900);
            check(f.counter("cueStart",1));check(f.output.bytes.size()==71520);check(!f.audio.localGated());
        });
        test("cue START flush at 800ms restarts full PCM and completes",()->{
            Fixture f=new Fixture();f.audio.startCue();f.tick(800);int before=f.output.bytes.size();f.audio.flush();f.tick(1900);
            check(f.counter("cueStart",2));check(f.output.bytes.size()-before==71520);check(f.counter("cueFlush",1));check(!f.audio.startCueBlocked());check(!f.audio.localGated());
        });
        test("cue START replay watchdog counts from requeue",()->{
            Fixture f=new Fixture();f.audio.startCue();f.tick(800);f.audio.flush();f.output.zero=true;f.tick(1800);f.output.zero=false;
            int before=f.output.bytes.size();f.tick(900);check(!f.audio.startCueBlocked());check(!f.audio.localGated());check(f.output.bytes.size()-before<71520);
        });
        test("cue START flush retry limited to one",()->{
            Fixture f=new Fixture();f.audio.startCue();f.tick(300);f.audio.flush();f.tick(300);f.audio.flush();int before=f.output.bytes.size();f.tick(1900);
            check(f.counter("cueStart",2));check(f.output.bytes.size()==before);check(!f.audio.localGated());
        });
        test("cue START priority retains early remote PCM and remote queue excludes cue",()->{
            Fixture f=new Fixture();f.audio.receive(pcm(1920));f.audio.startCue();f.tick(100);
            check(f.audio.queuedPlaybackMs()==40);check(f.audio.audible());f.tick(1900);check(f.output.bytes.size()==73440);
        });
        test("cue END waits PlaybackHead",()->{
            Fixture f=new Fixture();f.ready();long begin=f.time.now();f.audio.endCue();
            check(f.time.now()-begin>=1250);check(f.time.now()-begin<=2500);check(f.counter("cueEnd",1));
        });
        test("cue END once and ending ignores flush PCM new cues",()->{
            Fixture f=new Fixture();f.ready();f.audio.endCue();int flushes=f.output.flushes,before=f.output.bytes.size();
            f.audio.endCue();f.audio.flush();f.audio.receive(pcm(1920));f.audio.startCue();f.tick(100);
            check(f.output.flushes==flushes);check(f.output.bytes.size()==before);check(f.audio.queuedPlaybackMs()==0);check(f.counter("cueEnd",1));
        });
        test("cue END not ready returns immediately",()->{
            Fixture f=new Fixture();long before=f.time.now();f.audio.endCue();check(f.time.now()==before);check(f.counter("cueEnd",0));
        });
        test("cue END stalled PlaybackHead is bounded 2500ms",()->{
            Fixture f=new Fixture();f.ready();f.output.stall=true;long begin=f.time.now();f.audio.endCue();check(f.time.now()-begin>=2000&&f.time.now()-begin<=2500);check(f.counter("cueEnd",1));
        });
        test("cue END write failure fails fast",()->{
            Fixture f=new Fixture();f.ready();f.output.fail=true;long before=f.time.now();f.audio.endCue();check(f.time.now()-before<=5);check(f.counter("cueEnd",0));
        });
        test("cue malformed assets null empty odd oversized continue without fallback",()->{
            for(byte[] bad:new byte[][]{null,new byte[0],new byte[3],new byte[480002]}){
                Fixture f=new Fixture(bad,bad,true);f.audio.startCue();check(!f.audio.startCueBlocked());check(f.counter("cueLoadFail",2));
                f.audio.receive(pcm(1920));f.tick(500);check(f.output.bytes.size()==1920);check(f.counter("cueStart",0));
            }
        });
        test("cue START speech gate counter counts RMS300 only",()->{
            Fixture f=new Fixture();f.audio.startCue();f.audio.captureFrame(pcm(1920),f.time.now());f.audio.captureFrame(new byte[1920],f.time.now());
            check(f.counter("cueStartGateSpeech",1));f.audio.setMuted(true);f.audio.captureFrame(pcm(1920),f.time.now());check(f.counter("cueStartGateSpeech",1));f.audio.setMuted(false);f.tick(1900);f.audio.captureFrame(pcm(1920),f.time.now());check(f.counter("cueStartGateSpeech",1));
        });
        test("cue remote capture gate tracks hardware progress beyond 3 seconds",()->{
            Fixture f=new Fixture();f.ready();f.audio.receive(pcm(192000));
            for(int i=0;i<385;i++){f.audio.playbackStep();f.time.advance(10);check(f.audio.localGated());}
            check(f.audio.queuedPlaybackMs()>0);check(f.audio.localGated());
        });
        test("cue gain hook unity preserves bytes and clamps PCM16",()->{
            byte[] b={(byte)255,127,0,(byte)128};check(Arrays.equals(b,CallAudio.gainPcm(b,1.0)));check(Arrays.equals(b,CallAudio.gainPcm(b,2.0)));
        });
        test("cue START silence preroll and empty-play head realignment",()->{
            Fixture f=new Fixture();f.output.position=72000;f.output.written=72000;f.output.underrunCount=2;
            f.audio.startCue();check(f.counter("cueHeadExcessMs",3000));for(int i=0;i<20;i++)f.audio.playbackStep();
            byte[] bytes=f.output.bytes.toByteArray();check(bytes.length<=11520);
            for(byte value:bytes)check(value==0);
            f.output.underrunCount=5;f.tick(1900);
            check(Arrays.equals(f.output.bytes.toByteArray(),startBytes(60000)));
            check(f.counter("cueUnderrunDelta",3));check(!f.audio.startCueBlocked());
        });
        test("cue START diagnostics count zero partial gap and flush offset",()->{
            Fixture f=new Fixture();f.output.zero=true;f.audio.startCue();f.tick(20);
            check(!f.counter("cueWriteZero",0));f.output.zero=false;f.output.limit=960;f.tick(100);
            check(!f.counter("cueWritePartial",0));f.audio.flush();
            check(f.counter("cueFlush",1));check(!f.counter("cueFlushOffset",0));
        });
        test("v11 cue OFF writes silence while retaining START gate and tail",()->{
            Fixture f=new Fixture(pcm(60000),pcm(60000),false);f.audio.startCue();f.tick(100);
            check(f.audio.startCueBlocked());check(f.audio.localGated());f.tick(1440);check(f.audio.localGated());
            f.tick(300);check(!f.audio.localGated());check(!f.audio.startCueBlocked());check(f.counter("cueStart",1));
            check(f.output.bytes.size()==71520);for(byte b:f.output.bytes.toByteArray())check(b==0);
        });
        test("v11 cue OFF retains bounded END playback and writes only silence",()->{
            Fixture f=new Fixture(pcm(60000),pcm(60000),false);f.ready();long before=f.time.now();f.audio.endCue();
            check(f.time.now()-before>=1250);check(f.counter("cueEnd",1));for(byte b:f.output.bytes.toByteArray())check(b==0);
        });
        test("v11 only START and END exist and diagnostics have no think counters",()->{
            Fixture f=new Fixture();check(CallAudio.Cue.values().length==2);check(!f.audio.counters().contains("Think"));
        });
        System.out.println("CallAudio cue checks: "+count+" passed; synthetic data only.");
    }
}
