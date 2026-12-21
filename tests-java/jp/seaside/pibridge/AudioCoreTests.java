package jp.seaside.pibridge;

import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

/** Synthetic-only tests adapted from Pi Bridge CallTests and V052Tests. */
public final class AudioCoreTests {
    interface Checked {void run() throws Exception;}
    static int passed;
    static void check(boolean value){if(!value)throw new AssertionError();}
    static void test(String name,Checked c)throws Exception{c.run();passed++;System.out.println("PASS "+name);}
    static short[] join(short[] a,short[] b){short[] c=Arrays.copyOf(a,a.length+b.length);System.arraycopy(b,0,c,a.length,b.length);return c;}
    static byte[] pcm(int sample){byte[] b=new byte[1920];for(int i=0;i<b.length;i+=2){b[i]=(byte)sample;b[i+1]=(byte)(sample>>8);}return b;}
    static void silence(AudioCore.MicStats m,long from,long until){for(long t=from;t<=until;t+=40)m.frame(pcm(0),t,false,false,true);}
    static void audio() throws Exception {
        test("24k pass through PCM",() -> {short[] a={-32768,0,32767};check(Arrays.equals(a,new AudioCore.Resampler(24000).process(a,a.length)));});
        for(int rate:new int[]{48000,16000}) {
            test("resample chunk continuity "+rate,() -> {
                short[] a=new short[rate/25];for(int i=0;i<a.length;i++)a[i]=(short)(Math.sin(i*0.1)*15000);
                short[] expected=new AudioCore.Resampler(rate).process(a,a.length);AudioCore.Resampler r=new AudioCore.Resampler(rate);short[] actual=new short[0];
                for(int p=0;p<a.length;p+=37){short[] chunk=Arrays.copyOfRange(a,p,Math.min(p+37,a.length));actual=join(actual,r.process(chunk,chunk.length));}
                check(Arrays.equals(expected,actual));check(Math.abs(expected.length-960)<=1);
            });
        }
        test("48k LPF suppresses Nyquist",() -> {short[] a=new short[480];for(int i=0;i<a.length;i++)a[i]=(short)((i%2==0)?20000:-20000);short[] b=new AudioCore.Resampler(48000).process(a,a.length);for(int i=1;i<b.length;i++)check(b[i]==0);});
        test("16k interpolation known ramp",() -> {short[] b=new AudioCore.Resampler(16000).process(new short[]{0,300,600},3);check(Arrays.equals(b,new short[]{0,200,400,600}));});
        test("jitter 240ms prime",() -> {AudioCore.Jitter j=new AudioCore.Jitter();for(int i=0;i<5;i++)j.offer(new byte[1920],0);check(j.poll(0)==null);j.offer(new byte[1920],0);check(j.poll(0)!=null&&!j.priming());});
        test("jitter short tail 300ms timeout",() -> {AudioCore.Jitter j=new AudioCore.Jitter();j.offer(new byte[1920],10);check(j.poll(309)==null);check(j.poll(310)!=null);});
        test("jitter bound drops oldest",() -> {AudioCore.Jitter j=new AudioCore.Jitter();for(int i=0;i<41;i++){byte[] b=new byte[1920];b[0]=(byte)i;j.offer(b,0);}check(j.samples()==38400&&j.dropped==1);check(j.poll(0)[0]==1);});
        test("jitter underrun re-prime",() -> {AudioCore.Jitter j=new AudioCore.Jitter();j.offer(new byte[1920],0);check(j.poll(300)!=null);check(j.poll(300)==null&&j.priming());j.offer(new byte[1920],301);check(j.poll(301)==null);});
        test("jitter flush resets prime",() -> {AudioCore.Jitter j=new AudioCore.Jitter();for(int i=0;i<6;i++)j.offer(new byte[1920],0);check(j.poll(0)!=null);j.flush();check(j.samples()==0&&j.priming()&&j.poll(1000)==null);j.offer(new byte[1920],1000);check(j.poll(1000)==null);});
        test("gate idle releases; pending+tail blocks",() -> {AudioCore.Gate g=new AudioCore.Gate();check(!g.blocked(0,0,0,0,false));check(g.blocked(10,0,960,0,false));check(g.blocked(100,0,960,960,false));check(!g.blocked(161,0,960,960,false));});
        test("gate BT longer tail and flush",() -> {AudioCore.Gate g=new AudioCore.Gate();check(g.blocked(0,960,0,0,true));check(g.blocked(151,0,0,0,true));check(!g.blocked(251,0,0,0,true));g.reset();check(!g.blocked(0,0,0,0,true));});
    }
    static void regression()throws Exception{
        test("v052 gate opens at 3000ms with continuously progressing downlink",() -> {
            AudioCore.Gate g=new AudioCore.Gate();
            for(int t=0;t<3000;t++)check(g.blocked(t,960,t*24+960,t*24,false));
            check(!g.blocked(3000,960,72960,72000,false));
            for(int t=3040;t<20000;t+=40)check(!g.blocked(t,960,t*24+960,t*24,true));
        });
        test("v052 gate latch releases only after playback and tail end then rearms",() -> {
            AudioCore.Gate g=new AudioCore.Gate();check(g.blocked(0,960,0,0,true));
            check(!g.blocked(3000,960,0,0,true));check(!g.blocked(3001,0,0,0,true));
            check(!g.blocked(3300,0,0,0,true));check(g.blocked(3340,960,0,0,true));
        });
        test("v052 stale playback head drains after 2000ms without write clock extension",() -> {
            for(boolean bt:new boolean[]{false,true}){
                AudioCore.Gate g=new AudioCore.Gate();check(g.blocked(0,0,960,0,bt));
                for(int t=40;t<2000;t+=40)check(g.blocked(t,0,960+t,0,bt));
                check(g.blocked(1999,0,4000,0,bt));check(g.blocked(2000,0,4000,0,bt));
                check(!g.blocked(2000+(bt?250:150),0,5000,0,bt));
                // Head progresses again: old watermark is kept, new hardware audio is gated.
                check(g.blocked(2400,0,6000,100,bt));
            }
        });
        test("v052 head progress delays stall detection but never 3s fail-open",() -> {
            AudioCore.Gate g=new AudioCore.Gate();check(g.blocked(0,0,50000,0,false));
            check(g.blocked(1999,0,50000,24,false));check(g.blocked(2999,0,50000,24,false));
            check(!g.blocked(3000,0,50000,24,false));
        });
        test("v052 flush resets head watermark and gate for fresh audio",() -> {
            AudioCore.Gate g=new AudioCore.Gate();g.blocked(0,960,10000,0,false);g.blocked(3000,960,10000,0,false);
            g.reset();check(g.blocked(3040,0,960,0,false));
        });
        test("v052 repeated server flush cannot extend uninterrupted microphone suppression",() -> {
            AudioCore.Gate g=new AudioCore.Gate();
            for(int t=0;t<3000;t+=40){g.flushed();check(g.blocked(t,960,0,0,false));}
            g.flushed();check(!g.blocked(3000,960,0,0,false));
            g.flushed();check(!g.blocked(3040,960,0,0,false));
            g.flushed();check(!g.blocked(3080,0,0,0,false));check(g.blocked(3120,960,0,0,false));
        });
        test("v052 ordinary hardware playback keeps builtin and BT echo tails",() -> {
            for(boolean bt:new boolean[]{false,true}){
                AudioCore.Gate g=new AudioCore.Gate();int tail=bt?250:150;
                check(g.blocked(0,0,960,0,bt));check(g.blocked(40,0,960,480,bt));
                check(g.blocked(40+tail-51,0,960,960,bt));check(!g.blocked(40+tail-50,0,960,960,bt));
            }
        });
        test("v052 local beep tail shares the final fail-open decision",() -> {
            AudioCore.Gate g=new AudioCore.Gate();check(g.blocked(0,0,0,0,false,100000));
            check(g.blocked(2999,0,0,0,false,100000));check(!g.blocked(3000,0,0,0,false,100000));
        });
        test("v052 beep extensions cannot exceed queue plus 2000ms",() -> {
            AudioCore.BeepLimit b=new AudioCore.BeepLimit();b.queued(100);
            check(b.cap(400)==400&&b.cap(90000)==2100&&!b.expired(2099)&&b.expired(2100));
        });
        test("v052 RMS full scale negative samples do not overflow counters",() -> {
            AudioCore.MicStats m=new AudioCore.MicStats();m.frame(pcm(-32768),0,false,false,true);
            check(m.display(0,false).equals("RMS 32768・送信中"));
            m.frame(pcm(100),40,false,true,false);m.frame(pcm(50),80,true,true,false);
            check(m.counters().equals("capture=3 submitted=1 gated=1 maxRms=32768"));
        });
        test("v052 silence warning begins at 5000ms of sent near-zero frames",() -> {
            AudioCore.MicStats m=new AudioCore.MicStats();silence(m,0,4960);
            check(!m.display(4999,false).contains("無音"));m.frame(pcm(16),5000,false,false,true);
            check(m.display(5000,false).contains("マイク無音の可能性"));
            m.frame(pcm(17),5040,false,false,true);check(!m.display(5040,false).contains("無音"));
        });
        test("v052 mute and gate exclude silence time and reset prior warning",() -> {
            for(boolean gate:new boolean[]{false,true}){
                AudioCore.MicStats m=new AudioCore.MicStats();silence(m,0,5000);check(m.display(5000,false).contains("無音"));
                for(int t=5040;t<=12000;t+=40)m.frame(pcm(0),t,!gate,gate,false);
                check(!m.display(12000,!gate).contains("無音"));
                m.frame(pcm(0),12040,false,false,true);check(!m.display(12040,false).contains("無音"));
                silence(m,12080,17040);check(m.display(17040,false).contains("無音"));
            }
        });
        test("v052 immediate mute clears warning and unmute starts a fresh interval",() -> {
            AudioCore.MicStats m=new AudioCore.MicStats();silence(m,0,5000);m.mute(true);
            check(m.display(5001,true).contains("ミュート")&&!m.display(5001,true).contains("無音"));
            m.mute(false);m.frame(pcm(0),5040,false,false,true);check(!m.display(5040,false).contains("無音"));
        });
        test("v052 missing capture and unsubmitted frames never create silence warning",() -> {
            AudioCore.MicStats m=new AudioCore.MicStats();silence(m,0,5000);
            check(m.display(6000,false).equals("RMS --・入力待ち"));
            m.frame(pcm(0),10000,false,false,true);check(!m.display(10000,false).contains("無音"));
            for(int t=10040;t<=18000;t+=40)m.frame(pcm(0),t,false,false,false);
            check(!m.display(18000,false).contains("無音"));
        });
        test("I03 preinterrupted and repeatedly interrupted join waits before release",() -> {
            CountDownLatch running=new CountDownLatch(1),release=new CountDownLatch(1);
            Thread worker=new Thread(() -> {running.countDown();try{release.await();}catch(InterruptedException e){throw new AssertionError(e);}});worker.start();running.await();
            Thread current=Thread.currentThread();Thread interrupter=new Thread(() -> {
                try{Thread.sleep(20);current.interrupt();Thread.sleep(20);release.countDown();}catch(InterruptedException e){throw new AssertionError(e);}
            });interrupter.start();current.interrupt();
            check(AudioCore.awaitThread(worker,10000));check(current.isInterrupted());Thread.interrupted();interrupter.join();check(!worker.isAlive());
        });
        test("I04 delayed flush head reset never becomes 32bit wrap",() -> {
            AudioCore.PlaybackHead h=new AudioCore.PlaybackHead();h.start(0);check(h.position(100000,100000)==100000);
            h.reset();check(h.position(100000,0)==0);check(h.position(100000,960)==0);
            check(h.position(0,960)==0);check(h.position(480,960)==480);
            check(h.position(0,960)==0);
        });
        test("I04 genuine 32bit head wrap still accumulates",() -> {
            AudioCore.PlaybackHead h=new AudioCore.PlaybackHead();h.start(0xfffffff0L);
            check(h.position(16,64)==32);
        });
        test("L02 jitter slice copied once and isolated from caller",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter();byte[] b=new byte[1924];b[2]=7;
            j.offer(b,2,1920,0);b[2]=9;byte[] got=j.poll(301);check(got.length==1920&&got[0]==7);
        });
    }
    static void direct()throws Exception{
        test("audible PCM uses exact SDK RMS 300 boundary without overflow",() -> {
            check(!AudioCore.audiblePcm(pcm(0),0,1920));
            check(!AudioCore.audiblePcm(pcm(299),0,1920));
            check(AudioCore.audiblePcm(pcm(300),0,1920));
            check(AudioCore.audiblePcm(pcm(-32768),0,1920));
        });
        test("jitter audible accounting survives silence poll and flush",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(120000);
            j.offer(pcm(0),0);check(!j.audiblePending());
            j.offer(pcm(300),0);check(j.audiblePending());
            j.poll(300);check(j.audiblePending());
            j.poll(300);check(!j.audiblePending());
            j.offer(pcm(300),400);j.flush();check(!j.audiblePending());
        });
        test("oldest audible jitter discard cannot make silence audible",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(1920);
            j.offer(pcm(1000),0);j.offer(pcm(0),0);check(j.audiblePending());
            j.offer(pcm(0),0);check(j.dropped==1&&!j.audiblePending());
        });
        test("audible hardware tail bounded by lead plus 200ms and reset",() -> {
            AudioCore.AudibleTail tail=new AudioCore.AudibleTail();
            check(!tail.active(0));tail.wrote(100,960);
            check(tail.active(339)&&!tail.active(340));
            tail.wrote(400,5760);check(tail.active(839)&&!tail.active(840));
            tail.reset();check(!tail.active(401));
        });
        test("direct gate never fail-opens during 30 seconds progressive playback",() -> {
            AudioCore.Gate g=new AudioCore.Gate(false);
            for(int t=0;t<=30000;t+=40)check(g.blocked(t,960,t*24L+960,t*24L,true));
            check(!g.blocked(30251,0,720960,720960,true));
        });
        test("direct gate flushes do not open ongoing playback or beep",() -> {
            AudioCore.Gate g=new AudioCore.Gate(false);
            for(int t=0;t<=20000;t+=40){g.flushed();check(g.blocked(t,0,0,0,false,30000));}
            check(!g.blocked(30000,0,0,0,false,30000));
        });
        test("direct five-second jitter exact boundary and oldest discard",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(120000);
            for(int i=0;i<125;i++){byte[] b=pcm(i);j.offer(b,0);}
            check(j.samples()==120000&&j.dropped==0);
            j.offer(pcm(125),0);check(j.samples()==120000&&j.dropped==1);
            check(j.poll(0)[0]==1);
        });
        test("direct burst keeps five seconds and counts every discarded frame",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(120000);
            for(int i=0;i<250;i++)j.offer(pcm(0),0);
            check(j.samples()==120000&&j.dropped==125);
            int consumed=0;while(j.poll(300)!=null)consumed++;
            check(consumed==125&&j.samples()==0);
        });
        test("jitter rejects odd payload without altering queue",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(120000);j.offer(new byte[3],0);
            check(j.samples()==0&&j.dropped==0);
        });
        test("jitter configured bound rejects oversized single payload",() -> {
            AudioCore.Jitter j=new AudioCore.Jitter(120000);j.offer(new byte[240002],0);
            check(j.samples()==0&&j.dropped==0);
        });
        test("awaitThread timeout does not release live worker",() -> {
            CountDownLatch release=new CountDownLatch(1);
            Thread t=new Thread(() -> {try{release.await();}catch(InterruptedException e){throw new AssertionError(e);}});t.start();
            try{check(!AudioCore.awaitThread(t,10)&&t.isAlive());}
            finally{release.countDown();check(AudioCore.awaitThread(t,10000));}
        });
        test("awaitThread null current completed preserve interrupt",() -> {
            Thread.currentThread().interrupt();
            check(AudioCore.awaitThread(null,0)&&AudioCore.awaitThread(Thread.currentThread(),0));
            check(Thread.interrupted());
            Thread t=new Thread(() -> {});t.start();t.join();check(AudioCore.awaitThread(t,0));
        });
    }
    public static void main(String[] args)throws Exception{
        audio();regression();direct();
        System.out.println("JAVA TOTAL "+passed+" PASS (synthetic audio only)");
    }
}
