package jp.seaside.pibridge;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.*;
import android.media.audiofx.*;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Android audio adapter, including local PCM cues. The direct adapter owns uplink decisions; raw capture is delivered for priority gating. */
public final class CallAudio implements AutoCloseable {
    public interface Sink {void pcm(byte[] b);void failed();}
    private final Context context;private final Sink sink;private final Runnable focusLost;
    private final AudioManager manager;
    private final Object playbackLock=new Object();
    private final Object lifecycleLock=new Object();
    private volatile boolean cancelled,closed,localGated;
    private boolean started;
    private final AudioCore.Jitter jitter=new AudioCore.Jitter(120000);
    private final AudioCore.Gate gate=new AudioCore.Gate(false);
    private final List<AudioEffect> effects=new ArrayList<AudioEffect>();
    private AudioRecord record;private AudioTrack track;private AudioFocusRequest focus;
    private Thread capture,playback;
    private volatile boolean live,muted,bt;
    private boolean routeOwned;
    private volatile boolean aec,ns,agc;
    private final AudioCore.PlaybackRms playbackRms=new AudioCore.PlaybackRms();
    private int oldMode,rate;private boolean oldSpeaker,speakerChanged;
    private long written,remoteWritten;
    private final AudioCore.PlaybackHead playbackHead=new AudioCore.PlaybackHead();
    private byte[] pending; private int pendingOffset;private boolean pendingAudible;
    private final AudioCore.AudibleTail audibleTail=new AudioCore.AudibleTail();
    public enum Cue { START, END }
    /** Narrow hardware/clock seams keep this exact playback implementation testable on the JVM. */
    interface Output { int write(byte[] pcm,int offset,int length);long head();void flush();default void volume(float gain){}default int underruns(){return -1;} }
    interface Clock { long now();void pause(long ms) throws InterruptedException; }
    private final Clock clock;
    private Output output;
    private final byte[][] cuePcm=new byte[Cue.values().length][];
    private final ArrayDeque<long[]> remoteWrites=new ArrayDeque<long[]>();
    private Cue cue;private int cueOffset,cueSilenceRemaining;private long cueLastWriteAt;private long cueQueuedUntil,cueCompleteUntil,cueThrough,cueTailUntil;
    private boolean cueBegan,startRequeued,playbackReady,ending,outputFailed;
    private final AtomicBoolean endOnce=new AtomicBoolean();
    private long cueStart,cueEnd,cueLoadFail,cueStartGateSpeech;
    private long cueWriteZero,cueWritePartial,cueMaxGapMs,cueFlush,cueFlushOffset,cueHeadExcessMs,cueUnderrunDelta;private int cueUnderrunStart=-1;
    private final AudioCore.MicStats mic=new AudioCore.MicStats();
    private volatile String actualRoute="入力:未確認 出力:未確認";
    private long routeCheckedAt;
    // v0.31 route-acquisition classification: fixed labels and numbers only.
    private int routeAttempts;private long routeWaitMs;private volatile String routeOutcome="none";
    public volatile long gatedFrames;
    public CallAudio(Context c,Sink s,Runnable lost,byte[] start,byte[] end,boolean cueEnabled){
        context=c;sink=s;focusLost=lost;manager=(AudioManager)c.getSystemService(Context.AUDIO_SERVICE);
        clock=new Clock(){public long now(){return SystemClock.elapsedRealtime();}public void pause(long ms)throws InterruptedException{Thread.sleep(ms);}};
        loadCues(start,end,cueEnabled);
    }
    CallAudio(Output out,Clock time,byte[] start,byte[] end,boolean cueEnabled){
        context=null;manager=null;sink=new Sink(){public void pcm(byte[] b){}public void failed(){}};focusLost=()->{};
        output=out;clock=time;live=true;loadCues(start,end,cueEnabled);
    }
    private long now(){return clock.now();}
    // OFF uses zero gain through the same playback path, retaining all start/end gate timing.
    private void loadCues(byte[] start,byte[] end,boolean cueEnabled){
        validateCue(Cue.START,start,cueEnabled);validateCue(Cue.END,end,cueEnabled);
    }
    private void validateCue(Cue kind,byte[] pcm,boolean cueEnabled){
        // 10 seconds is a generous upper bound for these short local indicators.
        if(pcm==null||pcm.length==0||(pcm.length&1)!=0||pcm.length>480000){cueLoadFail++;return;}
        cuePcm[kind.ordinal()]=gainPcm(pcm,cueEnabled?1.0:0.0);
    }
    static byte[] gainPcm(byte[] pcm,double gain){
        byte[] out=pcm.clone();
        for(int i=0;i<out.length;i+=2){
            int x=(short)((pcm[i]&255)|(pcm[i+1]<<8));
            int scaled=(int)Math.max(Short.MIN_VALUE,Math.min(Short.MAX_VALUE,Math.round(x*gain)));
            out[i]=(byte)scaled;out[i+1]=(byte)(scaled>>8);
        }
        return out;
    }
    public void setMuted(boolean value){muted=value;mic.mute(value);}
    /** Per-track gain affects already queued speech without discarding PCM or
     * changing remote activity, capture gating, or the user's stream volume. */
    public void setPlaybackDucked(boolean value){synchronized(playbackLock){
        if(output!=null&&!closed)output.volume(value?0.2f:1.0f);
    }}
    public void startCue(){synchronized(playbackLock){
        if(!live||ending||playbackReady)return;
        if(output!=null&&written==0&&remoteWritten==0){
            long raw=output.head();
            cueHeadExcessMs=playbackHead.excess(raw,written)/24;
            playbackHead.align(raw,written);
            cueUnderrunStart=output.underruns();
        }
        playbackReady=true;offerCue(Cue.START);
    }}
    private boolean offerCue(Cue kind){
        if(ending&&kind!=Cue.END)return false;
        if(cue==kind||cue!=null&&cue.ordinal()>kind.ordinal()||cuePcm[kind.ordinal()]==null)return false;
        if(cue!=null){clearCue();flushOutput();}
        cue=kind;startTail=false;cueOffset=0;cueBegan=false;cueThrough=0;cueQueuedUntil=now()+2000;cueCompleteUntil=0;cueTailUntil=0;cueLastWriteAt=0;
        // Prime an empty communication track/SCO path with one buffer of silence before the audible start cue.
        cueSilenceRemaining=kind==Cue.START?11520:0;
        return true;
    }
    public boolean startCueBlocked(){synchronized(playbackLock){
        expireCue(now());return cue==Cue.START||(startTail&&now()<cueTailUntil);
    }}
    private boolean startTail;
    /** Called only by the driver's background shutdown worker. Never controls end-call ACK. */
    public void endCue(){
        if(!endOnce.compareAndSet(false,true))return;
        synchronized(playbackLock){
            if(!live||output==null||!playbackReady||outputFailed)return;
            
            ending=true;clearCue();clearDownlink();flushOutput();
            if(!offerCue(Cue.END))return;
        }
        long deadline=now()+2500;
        try{
            while(now()<deadline){
                synchronized(playbackLock){
                    if(!live||outputFailed)return;
                    playbackStep();expireCue(now());
                    // PlaybackHead, not successful writes, establishes completion.
                    if(cue==null)return;
                }
                clock.pause(5);
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        finally{synchronized(playbackLock){clearCue();}}
    }
    private void clearCue(){cue=null;cueOffset=0;cueSilenceRemaining=0;cueBegan=false;cueThrough=0;cueCompleteUntil=0;cueLastWriteAt=0;}
    private long remoteLead(long position){
        while(!remoteWrites.isEmpty()&&remoteWrites.peekFirst()[1]<=position)remoteWrites.removeFirst();
        long n=0;for(long[] span:remoteWrites)n+=Math.max(0,span[1]-Math.max(position,span[0]));return n;
    }
    public void start(boolean useBt) throws Exception {
        synchronized(lifecycleLock){
        if(started||cancelled)throw new AudioCore.Failure("AUDIO_CLOSED",false);
        started=true;
        synchronized(playbackLock){audibleTail.reset();}
        try {
            checkCancelled();
            AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            AudioFocusRequest requested=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(change -> {
                        if(change==AudioManager.AUDIOFOCUS_LOSS||change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)focusLost.run();
                    }).build();
            if(manager.requestAudioFocus(requested)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)throw new AudioCore.Failure("AUDIO_FOCUS",false);
            focus=requested;checkCancelled();
            oldMode=manager.getMode();oldSpeaker=manager.isSpeakerphoneOn();routeOwned=true;
            manager.setMode(AudioManager.MODE_IN_COMMUNICATION);route(useBt);checkCancelled();
            for(int r:new int[]{24000,48000,16000}) {
                int min=AudioRecord.getMinBufferSize(r,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
                if(min<=0)continue;
                AudioRecord candidate=null;
                try {
                    candidate=new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,r,AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,Math.max(min,r*2/5));
                    if(candidate.getState()==AudioRecord.STATE_INITIALIZED){record=candidate;rate=r;break;}
                }catch(RuntimeException ignored) { }
                if(candidate!=null)candidate.release();
            }
            checkCancelled();
            if(record==null)throw new AudioCore.Failure("AUDIO_RECORD_INIT",false);
            // Older API fallback explicitly selects built-in input, avoiding stale PTT SCO.
            if(!bt)for(AudioDeviceInfo device:manager.getDevices(AudioManager.GET_DEVICES_INPUTS))
                if(device.getType()==AudioDeviceInfo.TYPE_BUILTIN_MIC){record.setPreferredDevice(device);break;}
            int session=record.getAudioSessionId();
            effect(0,session);effect(1,session);effect(2,session);
            int min=AudioTrack.getMinBufferSize(24000,AudioFormat.CHANNEL_OUT_MONO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0)throw new AudioCore.Failure("AUDIO_PLAYBACK_INIT",false);
            track=new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(24000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(min,11520)).build();
            if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new AudioCore.Failure("AUDIO_PLAYBACK_INIT",false);
            checkCancelled();
            track.play();playbackHead.start(track.getPlaybackHeadPosition()&0xffffffffL);
            output=new Output(){
                public int write(byte[] pcm,int offset,int length){return track.write(pcm,offset,length,AudioTrack.WRITE_NON_BLOCKING);}
                public long head(){return track.getPlaybackHeadPosition()&0xffffffffL;}
                public void flush(){track.pause();track.flush();track.play();}
                public void volume(float gain){if(track.setVolume(gain)!=AudioTrack.SUCCESS)throw new IllegalStateException("AUDIO_VOLUME");}
                public int underruns(){try{return track.getUnderrunCount();}catch(RuntimeException ignored){return -1;}}
            };
            record.startRecording();if(record.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new AudioCore.Failure("AUDIO_RECORD_START",false);
            checkCancelled();
            live=true;capture=new Thread(this::capture,"call-capture");playback=new Thread(this::play,"call-playback");
            capture.start();playback.start();
        }catch(Exception e){
            // The owner reports initialization failure first, then invokes close on
            // its separate resource worker. A wedged HAL join must not hide failure
            // or postpone the bounded end-call transaction.
            live=false;throw e;
        }
        }
    }
    private void checkCancelled() throws AudioCore.Failure {
        if(cancelled)throw new AudioCore.Failure("AUDIO_CLOSED",false);
    }
    private void route(boolean useBt) throws InterruptedException {
        long began=now();
        try{
        if(Build.VERSION.SDK_INT<31){speakerOn();routeOutcome="speaker";return;}
        if(useBt&&context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED) {
            // v0.31: rescan and retry for up to 4s. The glasses may not be
            // listed yet or selection may be rejected once; both used to
            // fall back to the speaker immediately.
            long deadline=began+4000;
            try {
                while(!cancelled&&now()<deadline){
                    List<AudioDeviceInfo> candidates=new ArrayList<AudioDeviceInfo>();
                    for(int type:new int[]{AudioDeviceInfo.TYPE_BLE_HEADSET,AudioDeviceInfo.TYPE_BLUETOOTH_SCO})
                        for(AudioDeviceInfo d:manager.getAvailableCommunicationDevices())if(d.getType()==type){candidates.add(d);break;}
                    if(candidates.isEmpty()){clock.pause(250);continue;}
                    for(AudioDeviceInfo d:candidates){
                        if(cancelled||now()>=deadline)break;
                        routeAttempts++;
                        if(select(d,Math.min(deadline,now()+1500))){bt=true;routeOutcome="bt";return;}
                    }
                    if(!cancelled&&now()<deadline)clock.pause(250);
                }
            }catch(SecurityException ignored) { }
            if(cancelled){routeOutcome="cancelled";return;}
        }
        manager.clearCommunicationDevice();
        for(AudioDeviceInfo d:manager.getAvailableCommunicationDevices())if(d.getType()==AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            if(!select(d,now()+500))speakerOn();routeOutcome="speaker";return;
        }
        speakerOn();routeOutcome="speaker";
        }finally{routeWaitMs=now()-began;}
    }
    private void speakerOn(){speakerChanged=true;manager.setSpeakerphoneOn(true);}
    private boolean select(AudioDeviceInfo d,long deadline) throws InterruptedException {
        CountDownLatch changed=new CountDownLatch(1);
        AudioManager.OnCommunicationDeviceChangedListener listener=device -> {if(device!=null&&device.getId()==d.getId())changed.countDown();};
        manager.addOnCommunicationDeviceChangedListener(Runnable::run,listener);
        try {
            if(!manager.setCommunicationDevice(d))return false;
            AudioDeviceInfo current=manager.getCommunicationDevice();
            if(current!=null&&current.getId()==d.getId())return true;
            changed.await(Math.max(0,deadline-now()),TimeUnit.MILLISECONDS);
            current=manager.getCommunicationDevice();return current!=null&&current.getId()==d.getId();
        }finally{manager.removeOnCommunicationDeviceChangedListener(listener);}
    }
    public long droppedDownlink(){return jitter.dropped;}
    public boolean localGated(){synchronized(playbackLock){
        localGated=live&&output!=null&&captureBlocked(now());
        return localGated;
    }}
    public int rms(){return mic.rms();}
    public double playbackRms(){return playbackRms.value(now(),bt);}
    public boolean bluetoothRoute(){return bt;}
    public int recordingRate(){return rate;}
    public boolean isClosed(){return closed;}
    /** Downlink only: local cues must not extend remote drain or idle activity. */
    public long queuedPlaybackMs(){synchronized(playbackLock){
        if(output==null||closed)return 0;
        long samples=jitter.samples()+(pending==null?0:(pending.length-pendingOffset)/2)+remoteLead(head());
        return (samples+23)/24;
    }}
    public boolean audible(){synchronized(playbackLock){
        if(output==null||!live)return false;
        return jitter.audiblePending()||(pending!=null&&pendingAudible)||audibleTail.active(now());
    }}
    public String routeLabel(){return actualRoute;}
    public String diagnostic(){synchronized(playbackLock){return actualRoute+"\n"+mic.display(now(),muted)+"\n"+cueCounters()+" "+effectCounters();}}
    private String effectCounters(){return "aec="+(aec?1:0)+" ns="+(ns?1:0)+" agc="+(agc?1:0);}
    private String cueCounters(){return "cueStart="+cueStart+" cueEnd="+cueEnd+" cueLoadFail="+cueLoadFail+" cueStartGateSpeech="+cueStartGateSpeech+
        " cueWriteZero="+cueWriteZero+" cueWritePartial="+cueWritePartial+" cueMaxGapMs="+cueMaxGapMs+
        " cueFlush="+cueFlush+" cueFlushOffset="+cueFlushOffset+" cueHeadExcessMs="+cueHeadExcessMs+" cueUnderrunDelta="+cueUnderrunDelta;}
    public String counters(){synchronized(playbackLock){return mic.counters()+" "+cueCounters()+" "+effectCounters()+
        " routeAttempts="+routeAttempts+" routeWaitMs="+routeWaitMs+" routeOutcome="+routeOutcome;}}
    private static String deviceLabel(AudioDeviceInfo device){
        if(device==null)return "未確認";
        switch(device.getType()){
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
            case AudioDeviceInfo.TYPE_BLE_HEADSET:case AudioDeviceInfo.TYPE_BLE_SPEAKER:return "Bluetooth";
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:case AudioDeviceInfo.TYPE_BUILTIN_SPEAKER:
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE:return "本体";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:return "有線";
            case AudioDeviceInfo.TYPE_USB_DEVICE:case AudioDeviceInfo.TYPE_USB_HEADSET:return "USB";
            default:return "その他("+device.getType()+")";
        }
    }
    // Called only on the capture worker, before close can release either audio object.
    private void updateRoute(long now){
        if(routeCheckedAt!=0&&now-routeCheckedAt<500)return;
        String input="未確認",output="未確認";
        try{input=deviceLabel(record.getRoutedDevice());}catch(RuntimeException ignored){}
        try{
            AudioDeviceInfo device=track.getRoutedDevice();output=deviceLabel(device);
            if(device!=null)bt=isBluetooth(device);
        }catch(RuntimeException ignored){}
        actualRoute="入力:"+input+" 出力:"+output;routeCheckedAt=now;
    }
    private static boolean isBluetooth(AudioDeviceInfo device){
        int type=device.getType();
        return type==AudioDeviceInfo.TYPE_BLUETOOTH_SCO||type==AudioDeviceInfo.TYPE_BLUETOOTH_A2DP||
            type==AudioDeviceInfo.TYPE_BLE_HEADSET||type==AudioDeviceInfo.TYPE_BLE_SPEAKER;
    }
    private void effect(int kind,int session) {
        AudioEffect e=null;boolean enabled=false;
        try {
            if(kind==0&&AcousticEchoCanceler.isAvailable())e=AcousticEchoCanceler.create(session);
            if(kind==1&&NoiseSuppressor.isAvailable())e=NoiseSuppressor.create(session);
            if(kind==2&&AutomaticGainControl.isAvailable())e=AutomaticGainControl.create(session);
            if(e!=null){effects.add(e);enabled=e.setEnabled(true)==AudioEffect.SUCCESS&&e.getEnabled();}
        }catch(RuntimeException ignored) { }
        // API enablement only; this does not establish effective hardware echo cancellation.
        if(kind==0)aec=enabled;else if(kind==1)ns=enabled;else agc=enabled;
        Log.i("CallAudio","effect="+kind+" enabled="+(enabled?1:0));
    }
    public void receive(byte[] b){
        // A ready server can beat parallel hardware initialization. Retain its
        // bounded burst; playback waits for the readiness/audio merge and cue.
        synchronized(playbackLock){
            if(cancelled||closed||ending||b.length%2!=0)return;
            for(int p=0;p<b.length;p+=1920)jitter.offer(b,p,Math.min(1920,b.length-p),now());
        }
    }
    private long head() {
        return output==null?0:playbackHead.position(output.head(),written);
    }
    private void capture() {
        AudioCore.Resampler resampler=new AudioCore.Resampler(rate);short[] input=new short[rate/25];
        byte[] frame=new byte[1920];int pos=0;
        try {
            while(live) {
                int n=record.read(input,0,input.length,AudioRecord.READ_BLOCKING);
                if(n<=0){if(live)sink.failed();break;}
                short[] converted=resampler.process(input,n);
                for(short x:converted) {
                    frame[pos++]=(byte)x;frame[pos++]=(byte)(x>>8);
                    if(pos==frame.length) {
                        long now=now();updateRoute(now);
                        captureFrame(frame,now);
                        pos=0;
                    }
                }
            }
        }catch(RuntimeException e){if(live)sink.failed();}
    }
    void captureFrame(byte[] frame,long time){
        boolean gated,mute=muted;
        synchronized(playbackLock){gated=captureBlocked(time);}
        localGated=gated;
        if(gated&&!mute)gatedFrames++;
        boolean submitted=!mute&&!gated&&live;
        mic.frame(frame,time,mute,gated,submitted);
        synchronized(playbackLock){if(gated&&!mute&&startCueBlocked()&&AudioCore.audiblePcm(frame,0,frame.length))cueStartGateSpeech++;}
        // The bounded adapter copies this reused array and applies readiness > hold > mute > local gate.
        if(live)sink.pcm(frame);
    }
    // Caller holds playbackLock. Cue gating is independent from remote activity.
    private boolean captureBlocked(long time){
        expireCue(time);
        int queued=jitter.samples()+(pending==null?0:(pending.length-pendingOffset)/2);
        long lead=remoteLead(head());
        return gate.blocked(time,queued,remoteWritten,remoteWritten-lead,bt,0)||cue!=null||time<cueTailUntil;
    }
    private int tailMs(){return (bt?250:150)+40;}
    private void expireCue(long time){
        if(cue==null)return;
        if(cueBegan&&cueSilenceRemaining==0&&cueOffset==cuePcm[cue.ordinal()].length&&head()>=cueThrough){
            if(cue==Cue.START&&output!=null&&cueUnderrunStart>=0&&output.underruns()>=0)
                cueUnderrunDelta=Math.max(0,output.underruns()-cueUnderrunStart);
            startTail=cue==Cue.START;cueTailUntil=Math.max(cueTailUntil,time+tailMs());clearCue();return;
        }
        if(!cueBegan&&time>=cueQueuedUntil||cueCompleteUntil>0&&time>=cueCompleteUntil){
            clearCue();cueTailUntil=0;startTail=false;
            if(remoteLead(head())==0)flushOutput();
        }
    }
    private static final byte[] CUE_SILENCE=new byte[1920];
    private boolean writeCue(){
        if(cue==null)return false;
        byte[] pcm=cuePcm[cue.ordinal()];
        if(cueSilenceRemaining==0&&cueOffset==pcm.length)return false;
        try{
            boolean silence=cueSilenceRemaining>0;
            int length=silence?Math.min(1920,cueSilenceRemaining):Math.min(1920,pcm.length-cueOffset);
            int n=silence?output.write(CUE_SILENCE,0,length):output.write(pcm,cueOffset,length);
            if(n<0||(n&1)!=0||n>length)throw new IllegalStateException();
            if(cue==Cue.START){
                if(n==0)cueWriteZero++;else if(n<length)cueWritePartial++;
            }
            if(n>0){
                long at=now();
                if(cue==Cue.START&&cueLastWriteAt>0)cueMaxGapMs=Math.max(cueMaxGapMs,at-cueLastWriteAt);
                cueLastWriteAt=at;
                if(!cueBegan){
                    cueBegan=true;
                    if(cueCompleteUntil==0)cueCompleteUntil=at+(cueSilenceRemaining+pcm.length+47)/48+tailMs()+1000;
                    if(cue==Cue.START)cueStart++;else if(cue==Cue.END)cueEnd++;
                }
                if(silence)cueSilenceRemaining-=n;else cueOffset+=n;
                written+=n/2;cueThrough=written;
                // No AudibleTail update: only remote speech counts as activity.
            }
            return n>0;
        }catch(RuntimeException failed){outputFailed=true;clearCue();cueTailUntil=0;if(live&&!ending)sink.failed();return false;}
    }
    /** Single playback iteration, also used by synthetic-clock tests and shutdown drain. */
    boolean playbackStep(){synchronized(playbackLock){
        expireCue(now());
        if(!live||output==null||outputFailed||!playbackReady||written-head()>=5760)return false;
        if(cue!=null)return writeCue();
        if(ending)return false;
        if(pending==null){
            pending=jitter.poll(now());pendingOffset=0;
            pendingAudible=pending!=null&&AudioCore.audiblePcm(pending,0,pending.length);
        }
        if(pending==null)return false;
        int n=output.write(pending,pendingOffset,pending.length-pendingOffset);
        if(n<0||(n&1)!=0)throw new IllegalStateException();
        if(n>0){
            playbackRms.wrote(pending,pendingOffset,n,now());
            remoteWrites.addLast(new long[]{written,written+n/2});pendingOffset+=n;written+=n/2;remoteWritten+=n/2;
            if(pendingAudible)audibleTail.wrote(now(),Math.max(0,written-head()));
        }
        if(pendingOffset==pending.length){pending=null;pendingOffset=0;}
        return n>0;
    }}
    private void play(){
        try{while(live){if(!playbackStep())clock.pause(5);}}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        catch(RuntimeException failure){outputFailed=true;if(live)sink.failed();}
    }
    private void clearDownlink(){pending=null;pendingOffset=0;pendingAudible=false;jitter.flush();audibleTail.reset();remoteWrites.clear();playbackRms.clear();}
    private void flushOutput(){
        if(output!=null&&!outputFailed){
            try{output.flush();}catch(RuntimeException failure){outputFailed=true;if(live&&!ending)sink.failed();}
        }
        written=remoteWritten=0;cueThrough=0;playbackHead.reset();remoteWrites.clear();gate.flushed();
    }
    public void flush(){synchronized(playbackLock){
        if(ending)return;
        expireCue(now());Cue interrupted=cue;
        if(interrupted!=null){cueFlush++;cueFlushOffset=interrupted==Cue.START&&cueSilenceRemaining>0?-cueSilenceRemaining:cueOffset;}
        clearDownlink();
        if(!live)return;
        clearCue();flushOutput();
        if(interrupted==Cue.START&&!startRequeued){
            startRequeued=true;offerCue(Cue.START);
            // A replay has a fresh completion watchdog from this reinjection point.
            if(cue==Cue.START)cueCompleteUntil=now()+(cueSilenceRemaining+cuePcm[Cue.START.ordinal()].length+47)/48+tailMs()+1000;
        }else{
            
            if(interrupted!=null){cueTailUntil=now()+60;startTail=interrupted==Cue.START;}
        }
    }}
    @Override public void close() {
        // Flag cancellation before waiting for initialization's lock. start checks it
        // between owned-resource acquisitions, so close-before/during-start is safe.
        cancelled=true;live=false;
        synchronized(lifecycleLock){
        if(closed)return;
        live=false;
        if(playback!=null)playback.interrupt();
        if(record!=null)try{record.stop();}catch(RuntimeException ignored){}
        // Session worker may wait longer for a wedged HAL; never release an in-use object.
        while(!AudioCore.awaitThread(capture,1500)){}
        while(!AudioCore.awaitThread(playback,1500)){}
        synchronized(playbackLock){
            if(track!=null){
                try{track.pause();}catch(RuntimeException ignored){}
                try{track.flush();}catch(RuntimeException ignored){}
                try{track.release();}catch(RuntimeException ignored){}track=null;
            }
            jitter.flush();
            pending=null;pendingOffset=0;pendingAudible=false;audibleTail.reset();playbackRms.clear();
            clearCue();cueTailUntil=0;remoteWrites.clear();output=null;
        }
        for(AudioEffect e:effects)try{e.release();}catch(RuntimeException ignored){}effects.clear();
        if(record!=null){try{record.release();}catch(RuntimeException ignored){}record=null;}
        if(routeOwned){
            if(Build.VERSION.SDK_INT>=31)try{manager.clearCommunicationDevice();}catch(RuntimeException ignored){}
            if(speakerChanged)try{manager.setSpeakerphoneOn(oldSpeaker);}catch(RuntimeException ignored){}
            try{manager.setMode(oldMode);}catch(RuntimeException ignored){}
            routeOwned=false;speakerChanged=false;
        }
        if(focus!=null){try{manager.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}focus=null;}
        closed=true;localGated=false;
        }
    }
}
