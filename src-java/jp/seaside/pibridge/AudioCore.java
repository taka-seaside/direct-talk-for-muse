package jp.seaside.pibridge;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;

/** Pure Java 8 audio algorithms imported from Pi Bridge v0.55; no transport dependency. */
public final class AudioCore {
    private AudioCore(){}
    /** Millisecond ring of written remote RMS peaks. Bounded even with tiny partial writes.
     * Values precede device volume; a louder call volume can increase the real echo ratio. */
    public static final class PlaybackRms {
        private final long[] times=new long[601];
        private final double[] levels=new double[601];
        private volatile double peak;
        public PlaybackRms(){Arrays.fill(times,-1);}
        public synchronized void wrote(byte[] pcm,int offset,int length,long now){
            if(length<=0)return;
            long energy=0;
            for(int i=offset;i<offset+length;i+=2){int x=(short)((pcm[i]&255)|(pcm[i+1]<<8));energy+=(long)x*x;}
            double rms=Math.min(32767,Math.sqrt((double)energy/(length/2)));
            int slot=(int)(now%times.length);
            levels[slot]=times[slot]==now?Math.max(levels[slot],rms):rms;times[slot]=now;
        }
        public synchronized double value(long now,boolean bluetooth){
            double max=0;int window=bluetooth?600:400;
            for(int i=0;i<times.length;i++)if(times[i]>=0&&now-times[i]>=0&&now-times[i]<window)max=Math.max(max,levels[i]);
            peak=max;return peak;
        }
        public synchronized void clear(){Arrays.fill(times,-1);Arrays.fill(levels,0);peak=0;}
    }
    public static final class Failure extends IOException {
        public final boolean retryable;
        public Failure(String safe,boolean retry){super(safe);retryable=retry;}
    }
    /** SDK playback activity threshold. Integer energy avoids RMS rounding at 300. */
    public static boolean audiblePcm(byte[] pcm,int offset,int length){
        if(length==0||length%2!=0)return false;
        long energy=0;
        for(int i=offset;i<offset+length;i+=2){
            int value=(short)((pcm[i]&255)|(pcm[i+1]<<8));energy+=(long)value*value;
        }
        return energy>=(long)(length/2)*300*300;
    }
    /** Expected hardware completion plus SDK's 200ms settle, only for audible writes. */
    public static final class AudibleTail {
        private long until;
        public void wrote(long now,long leadSamples){until=Math.max(until,now+(leadSamples+23)/24+200);}
        public boolean active(long now){return now<until;}
        public void reset(){until=0;}
    }
    /** Streaming 48k LPF decimator / 16k linear interpolation. State survives chunks. */
    public static final class Resampler {
        private final int rate;private long index,nextTick;private short previous,older;
        public Resampler(int r){if(r!=16000&&r!=24000&&r!=48000)throw new IllegalArgumentException();rate=r;}
        public short[] process(short[] input,int count) {
            short[] out=new short[count*2+4];int n=0;
            for(int i=0;i<count;i++,index++) {
                short x=input[i];
                if(rate==24000)out[n++]=x;
                else if(rate==48000) {if((index&1)==1)out[n++]=(short)((older+2*previous+x)/4);older=previous;previous=x;}
                else {
                    if(index==0){previous=x;continue;}
                    long right=index*3;
                    while(nextTick<=right){long offset=nextTick-(index-1)*3;out[n++]=(short)(previous+(x-previous)*offset/3);nextTick+=2;}
                    previous=x;
                }
            }
            return Arrays.copyOf(out,n);
        }
    }
    public static final class Jitter {
        private static final class Chunk {
            final byte[] pcm;final boolean audible;
            Chunk(byte[] bytes){pcm=bytes;audible=audiblePcm(bytes,0,bytes.length);}
        }
        private final ArrayDeque<Chunk> queue=new ArrayDeque<Chunk>();
        private int audibleFrames;
        private int samples;private long first=-1;private boolean playing;public volatile long dropped;
        private final int maxSamples;
        public Jitter(){this(38400);}
        public Jitter(int limit){if(limit<=0)throw new IllegalArgumentException();maxSamples=limit;}
        public synchronized void offer(byte[] b,long now) {
            offer(b,0,b.length,now);
        }
        public synchronized void offer(byte[] b,int offset,int length,long now) {
            if(length==0||length%2!=0||length/2>maxSamples)return;
            while(samples+length/2>maxSamples&&!queue.isEmpty()){
                Chunk removed=queue.removeFirst();samples-=removed.pcm.length/2;if(removed.audible)audibleFrames--;dropped++;
            }
            if(queue.isEmpty()&&!playing)first=now;
            Chunk added=new Chunk(Arrays.copyOfRange(b,offset,offset+length));
            queue.addLast(added);samples+=length/2;if(added.audible)audibleFrames++;notifyAll();
        }
        public synchronized byte[] poll(long now) {
            if(queue.isEmpty()){playing=false;first=-1;return null;}
            if(!playing && samples<5760 && now-first<300)return null;
            playing=true;Chunk next=queue.removeFirst();samples-=next.pcm.length/2;if(next.audible)audibleFrames--;return next.pcm;
        }
        public synchronized boolean audiblePending(){return audibleFrames>0;}
        public synchronized int samples(){return samples;}
        public synchronized void flush(){queue.clear();samples=0;audibleFrames=0;first=-1;playing=false;notifyAll();}
        public synchronized boolean priming(){return !playing;}
    }
    public static final class PlaybackHead {
        private long last,wrap,base;
        private boolean resetting;
        public void start(long raw){last=base=raw&0xffffffffL;wrap=0;resetting=false;}
        public void reset(){last=wrap=base=0;resetting=true;}
        private long unwrapped(long raw){
            raw&=0xffffffffL;
            if(raw<last&&last-raw>(1L<<31))wrap+=1L<<32;
            last=raw;return wrap+raw;
        }
        /** Frames the hardware counter advanced beyond data actually written (empty-play underrun). */
        public long excess(long raw,long written){
            if(resetting)return 0;
            return Math.max(0,unwrapped(raw)-base-written);
        }
        /** Rebase before the first audible data so empty-play frames do not erase playback lead. */
        public boolean align(long raw,long written){
            if(resetting)return false;
            long current=unwrapped(raw);
            if(current-base<written)return false;
            base=current-written;return true;
        }
        public long position(long raw,long written){
            raw &= 0xffffffffL;
            if(resetting){if(raw>written)return 0;resetting=false;}
            return Math.min(written,Math.max(0,unwrapped(raw)-base));
        }
    }
    /** Bounded join that preserves interruption without skipping cleanup waits. */
    public static boolean awaitThread(Thread t,long timeoutMs) {
        if(t==null||t==Thread.currentThread())return true;
        boolean interrupted=Thread.interrupted();long end=System.nanoTime()/1_000_000L+timeoutMs;
        try {
            while(t.isAlive()){
                long left=end-System.nanoTime()/1_000_000L;if(left<=0)return false;
                try{t.join(left);}catch(InterruptedException e){interrupted=true;}
            }
            return true;
        }finally{if(interrupted)Thread.currentThread().interrupt();}
    }
    public static final class Gate {
        public static final int BUILTIN_TAIL_MS=150,BT_TAIL_MS=250;
        public static final int MAX_BLOCK_MS=3000,HEAD_STALL_MS=2000;
        private long tailUntil,blockedSince=-1,lastHead,progressAt=-1,drainedThrough;
        private boolean open;
        private final boolean failOpen;
        public Gate(){this(true);}
        public Gate(boolean enabled){failOpen=enabled;}
        public synchronized boolean blocked(long now,int queued,long written,long head,boolean bt) {
            return blocked(now,queued,written,head,bt,0);
        }
        public synchronized boolean blocked(long now,int queued,long written,long head,boolean bt,long localTailUntil) {
            if(progressAt<0||head!=lastHead||written<=head){lastHead=head;progressAt=now;}
            // Ignore stale hardware lead without changing the real write/head counters.
            if(written>head&&now-progressAt>=HEAD_STALL_MS)drainedThrough=written;
            long pending=queued+Math.max(0,written-Math.max(head,drainedThrough));
            if(pending>0)tailUntil=now+(bt?BT_TAIL_MS:BUILTIN_TAIL_MS);
            boolean demand=pending*1000/24000+Math.max(0,tailUntil-now)>50||now<localTailUntil;
            if(!demand){blockedSince=-1;open=false;return false;}
            if(blockedSince<0)blockedSince=now;
            if(failOpen&&now-blockedSince>=MAX_BLOCK_MS)open=true;
            // Latch until all playback demand has ended; no repeated 3s microphone outages.
            return !open;
        }
        public synchronized void flushed(){tailUntil=0;progressAt=-1;lastHead=drainedThrough=0;}
        public synchronized void reset(){flushed();blockedSince=-1;open=false;}
        public synchronized void discardLocal(long through,boolean localOnly){
            drainedThrough=Math.max(drainedThrough,through);
            if(localOnly)tailUntil=0;
        }
    }
    public static final class BeepLimit {
        public static final int MAX_MS=2000;
        private long deadline;
        public void queued(long now){deadline=now+MAX_MS;}
        public boolean expired(long now){return deadline>0&&now>=deadline;}
        public long cap(long tail){return Math.min(deadline,tail);}
    }
    /** PCM levels only; never retains microphone content. Times use the monotonic audio clock. */
    public static final class MicStats {
        public static final int SILENT_RMS=16,SILENT_MS=5000,FRESH_MS=500;
        private long capture,sent,gated,lastAt=-1,silentSince=-1;
        private int rms,maxRms;private boolean blocked,muted;
        public synchronized void mute(boolean value){muted=value;silentSince=-1;}
        public synchronized void frame(byte[] pcm,long now,boolean mute,boolean gate,boolean submitted){
            long energy=0;int samples=pcm.length/2;
            for(int i=0;i+1<pcm.length;i+=2){int x=(short)((pcm[i]&255)|(pcm[i+1]<<8));energy+=(long)x*x;}
            rms=samples==0?0:(int)Math.round(Math.sqrt((double)energy/samples));maxRms=Math.max(maxRms,rms);
            capture++;if(submitted)sent++;if(gate&&!mute)gated++;
            if(lastAt<0||now-lastAt>FRESH_MS||mute||gate||!submitted||rms>SILENT_RMS)silentSince=-1;
            if(!mute&&!gate&&submitted&&rms<=SILENT_RMS&&silentSince<0)silentSince=now;
            lastAt=now;muted=mute;blocked=gate;
        }
        public synchronized String display(long now,boolean mute){
            boolean fresh=lastAt>=0&&now-lastAt<=FRESH_MS;
            String state=mute?"ミュート":!fresh?"入力待ち":blocked?"抑止中（gated）":"送信中";
            boolean silent=fresh&&!mute&&!muted&&!blocked&&silentSince>=0&&now-silentSince>=SILENT_MS;
            return "RMS "+(fresh?Integer.toString(rms):"--")+"・"+state+(silent?"\nマイク無音の可能性":"");
        }
        public synchronized int rms(){return rms;}
        public synchronized String counters(){return "capture="+capture+" submitted="+sent+" gated="+gated+" maxRms="+maxRms;}
    }
}
