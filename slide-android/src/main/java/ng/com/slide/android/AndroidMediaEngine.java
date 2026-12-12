package ng.com.slide.android;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.projection.MediaProjection;
import android.util.DisplayMetrics;
import ng.com.slide.ConnectionState;
import ng.com.slide.IceServerConfig;
import ng.com.slide.ScreenSource;
import ng.com.slide.SlideException;
import ng.com.slide.VideoKind;
import ng.com.slide.media.IceCandidateInfo;
import ng.com.slide.media.MediaEngine;
import ng.com.slide.media.PcmSource;
import ng.com.slide.media.RtcPeer;
import ng.com.slide.media.RtcPeerEvents;
import ng.com.slide.media.Sdp;
import org.webrtc.Camera1Enumerator;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraEnumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpTransceiver;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoCapturer;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link MediaEngine} for native Android on libwebrtc. Create it once per call, before {@code SlideClient.join}.
 * You must hold RECORD_AUDIO (and CAMERA before turning the camera on).
 * Render video with {@code org.webrtc.SurfaceViewRenderer}: call {@code renderer.init(engine.eglContext(), null)} then
 * {@link #attachRemoteVideo} / {@link #attachLocalCamera}.
 */
public final class AndroidMediaEngine implements MediaEngine {
    private static boolean factoryInitialised;

    private static final class ProxySink implements VideoSink {
        volatile VideoSink target;
        @Override public void onFrame(org.webrtc.VideoFrame f) { VideoSink t = target; if (t != null) t.onFrame(f); }
    }

    private final Context ctx;
    private final EglBase egl = EglBase.create();
    private final PeerConnectionFactory factory;
    private final AudioSource audioSource;
    private final AudioTrack audioTrack;
    private final VideoSource camSource, screenSource;
    private final VideoTrack camTrack, screenTrack;
    private final AudioManager audioManager;
    private final int oldAudioMode;
    private final Map<String, ProxySink> proxies = new ConcurrentHashMap<>();
    private final Map<String, AndroidPeer> peers = new ConcurrentHashMap<>();
    private final PcmSource pcm = new PcmSource() {
        @Override public void start(Listener l) { pcmListener = l; }
        @Override public void stop() { pcmListener = null; }
    };
    private volatile PcmSource.Listener pcmListener;
    private PeerConnection.RTCConfiguration rtc;
    private CameraVideoCapturer camCapturer;
    private SurfaceTextureHelper camHelper, screenHelper;
    private VideoCapturer screenCapturer;
    private Intent projectionPermission;
    private Runnable onScreenShareStopped;
    private boolean frontCamera = true, closed;

    public AndroidMediaEngine(Context context) {
        ctx = context.getApplicationContext();
        synchronized (AndroidMediaEngine.class) {
            if (!factoryInitialised) {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(ctx).createInitializationOptions());
                factoryInitialised = true;
            }
        }
        JavaAudioDeviceModule adm = JavaAudioDeviceModule.builder(ctx)
                .setUseHardwareAcousticEchoCanceler(true).setUseHardwareNoiseSuppressor(true)
                .setSamplesReadyCallback(samples -> {
                    PcmSource.Listener l = pcmListener;
                    if (l != null && samples.getAudioFormat() == AudioFormat.ENCODING_PCM_16BIT)
                        l.onPcm(samples.getData(), samples.getSampleRate(), samples.getChannelCount());
                })
                .createAudioDeviceModule();
        factory = PeerConnectionFactory.builder()
                .setAudioDeviceModule(adm)
                .setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), true, true))
                .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()))
                .createPeerConnectionFactory();
        adm.release(); // the factory keeps its own reference
        audioSource = factory.createAudioSource(new MediaConstraints());
        audioTrack = factory.createAudioTrack("mic", audioSource);
        camSource = factory.createVideoSource(false);
        camTrack = factory.createVideoTrack("cam", camSource);
        screenSource = factory.createVideoSource(true);
        screenTrack = factory.createVideoTrack("screen", screenSource);
        audioManager = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        oldAudioMode = audioManager.getMode();
    }

    // ------------------------------------------------------------ Android-specific API

    /** EGL context to pass to {@code SurfaceViewRenderer.init(...)}. */
    public EglBase.Context eglContext() { return egl.getEglBaseContext(); }

    /** Show someone's camera or screen. Pass null to detach. Works before they appear. */
    public void attachRemoteVideo(String peerId, VideoKind kind, VideoSink sink) { proxy(peerId + "|" + kind).target = sink; }

    /** Show your own camera preview. Pass null to detach. */
    public void attachLocalCamera(VideoSink sink) { proxy("local|CAMERA").target = sink; if (sink != null) camTrack.addSink(proxy("local|CAMERA")); }

    private ProxySink proxy(String key) {
        ProxySink p = proxies.get(key);
        if (p == null) { p = new ProxySink(); ProxySink old = proxies.putIfAbsent(key, p); if (old != null) p = old; }
        return p;
    }

    public void setUseFrontCamera(boolean front) { frontCamera = front; }

    /** Flip between front and back camera while the camera is on. */
    public void switchCamera() { if (camCapturer != null) camCapturer.switchCamera(null); }

    public void setSpeakerphoneOn(boolean on) { audioManager.setSpeakerphoneOn(on); }

    /**
     * Screen sharing needs the result of {@code MediaProjectionManager.createScreenCaptureIntent()}: pass the Intent
     * you got in onActivityResult here, then call {@code client.startScreenShare("screen")}. On Android 10+ run a
     * foreground service of type mediaProjection first. The permission can be used once.
     */
    public void setScreenCapturePermission(Intent resultData) { projectionPermission = resultData; }

    /** Called when the system stops projection (user tapped the status-bar chip). Call {@code client.stopScreenShare()} in it. */
    public void setOnScreenShareStopped(Runnable r) { onScreenShareStopped = r; }

    // ------------------------------------------------------------ MediaEngine

    @Override public void initialize(List<IceServerConfig> iceServers) {
        List<PeerConnection.IceServer> list = new ArrayList<>();
        for (IceServerConfig s : iceServers) {
            PeerConnection.IceServer.Builder b = PeerConnection.IceServer.builder(s.urls);
            if (s.username != null) b.setUsername(s.username);
            if (s.credential != null) b.setPassword(s.credential);
            list.add(b.createIceServer());
        }
        rtc = new PeerConnection.RTCConfiguration(list);
        rtc.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        audioManager.setMode(AudioManager.MODE_IN_COMMUNICATION);
    }

    @Override public RtcPeer createPeer(String remoteId, RtcPeerEvents events) {
        AndroidPeer p = new AndroidPeer(remoteId, events);
        peers.put(remoteId, p);
        return p;
    }

    @Override public void setMicEnabled(boolean enabled) { audioTrack.setEnabled(enabled); }

    @Override public synchronized void setCameraEnabled(boolean on) {
        if (!on) { stopCamera(); return; }
        if (camCapturer != null) return;
        CameraEnumerator en = Camera2Enumerator.isSupported(ctx) ? new Camera2Enumerator(ctx) : new Camera1Enumerator(true);
        CameraVideoCapturer cap = null;
        for (String n : en.getDeviceNames()) {
            if (en.isFrontFacing(n) == frontCamera) { cap = en.createCapturer(n, null); if (cap != null) break; }
        }
        if (cap == null) for (String n : en.getDeviceNames()) { cap = en.createCapturer(n, null); if (cap != null) break; }
        if (cap == null) throw new SlideException("No camera was found.");
        camHelper = SurfaceTextureHelper.create("slide-cam", egl.getEglBaseContext());
        cap.initialize(camHelper, ctx, camSource.getCapturerObserver());
        cap.startCapture(640, 480, 24);
        camCapturer = cap;
    }

    private synchronized void stopCamera() {
        if (camCapturer == null) return;
        try { camCapturer.stopCapture(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        camCapturer.dispose(); camCapturer = null;
        if (camHelper != null) { camHelper.dispose(); camHelper = null; }
    }

    @Override public List<ScreenSource> screenSources() {
        return projectionPermission == null ? Collections.<ScreenSource>emptyList()
                : Collections.singletonList(new ScreenSource("screen", "Entire screen"));
    }

    @Override public synchronized void startScreenShare(String sourceId) {
        if (projectionPermission == null) throw new SlideException("Screen capture permission was not granted.");
        if (screenCapturer != null) return;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        double s = Math.min(1.0, 1280.0 / Math.max(dm.widthPixels, dm.heightPixels));
        screenCapturer = new ScreenCapturerAndroid(projectionPermission, new MediaProjection.Callback() {
            @Override public void onStop() { Runnable r = onScreenShareStopped; if (r != null) r.run(); }
        });
        screenHelper = SurfaceTextureHelper.create("slide-screen", egl.getEglBaseContext());
        screenCapturer.initialize(screenHelper, ctx, screenSource.getCapturerObserver());
        screenCapturer.startCapture((int) (dm.widthPixels * s), (int) (dm.heightPixels * s), 15);
        projectionPermission = null; // single use
    }

    @Override public synchronized void stopScreenShare() {
        if (screenCapturer == null) return;
        try { screenCapturer.stopCapture(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        screenCapturer.dispose(); screenCapturer = null;
        if (screenHelper != null) { screenHelper.dispose(); screenHelper = null; }
    }

    @Override public PcmSource pcmSource() { return pcm; }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        pcmListener = null;
        for (AndroidPeer p : peers.values()) p.close();
        peers.clear();
        stopCamera(); stopScreenShare();
        try { audioManager.setMode(oldAudioMode); } catch (Throwable ignored) { }
        try { audioTrack.dispose(); camTrack.dispose(); screenTrack.dispose(); audioSource.dispose(); camSource.dispose(); screenSource.dispose(); factory.dispose(); } catch (Throwable ignored) { }
        try { egl.release(); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ one peer connection

    private final class AndroidPeer implements RtcPeer, PeerConnection.Observer {
        private final String id;
        private final RtcPeerEvents ev;
        private final PeerConnection pc;
        private final DataChannel dc;
        private final List<VideoTrack> attached = Collections.synchronizedList(new ArrayList<VideoTrack>());
        private final List<VideoSink> sinkRefs = Collections.synchronizedList(new ArrayList<VideoSink>());

        AndroidPeer(String id, RtcPeerEvents ev) {
            this.id = id; this.ev = ev;
            pc = factory.createPeerConnection(rtc, this);
            if (pc == null) throw new SlideException("Could not create a peer connection.");
            List<String> stream = Collections.singletonList("slide");
            // Fixed slots, in the same order as the web page: audio, camera, screen
            pc.addTrack(audioTrack, stream);
            pc.addTrack(camTrack, stream);
            pc.addTrack(screenTrack, stream);
            DataChannel.Init init = new DataChannel.Init();
            init.ordered = true; init.negotiated = true; init.id = 1;
            dc = pc.createDataChannel("files", init);
            dc.registerObserver(new DataChannel.Observer() {
                @Override public void onBufferedAmountChange(long previous) { }
                @Override public void onStateChange() { }
                @Override public void onMessage(DataChannel.Buffer b) {
                    ByteBuffer d = b.data;
                    byte[] bytes = new byte[d.remaining()];
                    d.get(bytes);
                    if (b.binary) AndroidPeer.this.ev.onChannelBinary(bytes);
                    else AndroidPeer.this.ev.onChannelText(new String(bytes, StandardCharsets.UTF_8));
                }
            });
        }

        // ---- observer
        @Override public void onRenegotiationNeeded() { ev.onNegotiationNeeded(); }
        @Override public void onIceCandidate(IceCandidate c) { ev.onIceCandidate(new IceCandidateInfo(c.sdp, c.sdpMid, c.sdpMLineIndex)); }
        @Override public void onConnectionChange(PeerConnection.PeerConnectionState s) {
            ConnectionState m;
            switch (s) {
                case CONNECTED: m = ConnectionState.CONNECTED; break;
                case CONNECTING: m = ConnectionState.CONNECTING; break;
                case DISCONNECTED: m = ConnectionState.DISCONNECTED; break;
                case FAILED: m = ConnectionState.FAILED; break;
                case CLOSED: m = ConnectionState.CLOSED; break;
                default: m = ConnectionState.NEW;
            }
            ev.onConnectionState(m);
        }
        @Override public void onTrack(RtpTransceiver t) {
            MediaStreamTrack tr = t.getReceiver().track();
            if (!(tr instanceof VideoTrack)) return;
            int slot = 0; // first video slot = camera, second = screen
            for (RtpTransceiver x : pc.getTransceivers()) {
                MediaStreamTrack xt = x.getReceiver().track();
                if (xt == null || !MediaStreamTrack.VIDEO_TRACK_KIND.equals(xt.kind())) continue;
                if (xt.id().equals(tr.id())) break;
                slot++;
            }
            VideoSink sink = proxy(id + "|" + (slot == 0 ? VideoKind.CAMERA : VideoKind.SCREEN));
            VideoTrack vt = (VideoTrack) tr;
            vt.addSink(sink);
            attached.add(vt); sinkRefs.add(sink);
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState s) { }
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState s) { }
        @Override public void onIceConnectionReceivingChange(boolean b) { }
        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState s) { }
        @Override public void onIceCandidatesRemoved(IceCandidate[] c) { }
        @Override public void onAddStream(MediaStream s) { }
        @Override public void onRemoveStream(MediaStream s) { }
        @Override public void onDataChannel(DataChannel d) { }

        // ---- RtcPeer
        @Override public CompletableFuture<Sdp> createOffer() {
            final CompletableFuture<Sdp> f = new CompletableFuture<>();
            pc.createOffer(new Obs() {
                @Override public void onCreateSuccess(final SessionDescription d) {
                    setLocal(d).whenComplete((v, e) -> { if (e != null) f.completeExceptionally(e); else f.complete(new Sdp("offer", d.description)); });
                }
                @Override public void onCreateFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            }, new MediaConstraints());
            return f;
        }

        @Override public CompletableFuture<Sdp> acceptOffer(final Sdp offer) {
            CompletableFuture<Void> pre = pc.signalingState() == PeerConnection.SignalingState.HAVE_LOCAL_OFFER
                    ? setLocal(new SessionDescription(SessionDescription.Type.ROLLBACK, ""))
                    : CompletableFuture.<Void>completedFuture(null);
            return pre.thenCompose(v -> setRemote(new SessionDescription(SessionDescription.Type.OFFER, offer.sdp)))
                    .thenCompose(v -> createAnswer())
                    .thenCompose(d -> setLocal(d).thenApply(v -> new Sdp("answer", d.description)));
        }

        @Override public CompletableFuture<Void> acceptAnswer(Sdp answer) { return setRemote(new SessionDescription(SessionDescription.Type.ANSWER, answer.sdp)); }

        private CompletableFuture<SessionDescription> createAnswer() {
            final CompletableFuture<SessionDescription> f = new CompletableFuture<>();
            pc.createAnswer(new Obs() {
                @Override public void onCreateSuccess(SessionDescription d) { f.complete(d); }
                @Override public void onCreateFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            }, new MediaConstraints());
            return f;
        }

        private CompletableFuture<Void> setLocal(SessionDescription d) {
            final CompletableFuture<Void> f = new CompletableFuture<>();
            pc.setLocalDescription(new Obs() {
                @Override public void onSetSuccess() { f.complete(null); }
                @Override public void onSetFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            }, d);
            return f;
        }

        private CompletableFuture<Void> setRemote(SessionDescription d) {
            final CompletableFuture<Void> f = new CompletableFuture<>();
            pc.setRemoteDescription(new Obs() {
                @Override public void onSetSuccess() { f.complete(null); }
                @Override public void onSetFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            }, d);
            return f;
        }

        @Override public void addIceCandidate(IceCandidateInfo c) {
            try { pc.addIceCandidate(new IceCandidate(c.sdpMid, c.sdpMLineIndex, c.candidate)); } catch (Throwable ignored) { }
        }
        @Override public boolean isStable() { return pc.signalingState() == PeerConnection.SignalingState.STABLE; }
        @Override public void restartIce() { pc.restartIce(); }
        @Override public boolean isChannelOpen() { return dc.state() == DataChannel.State.OPEN; }
        @Override public long channelBufferedAmount() { return dc.bufferedAmount(); }
        @Override public void sendText(String text) { dc.send(new DataChannel.Buffer(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)), false)); }
        @Override public void sendBinary(byte[] data) { dc.send(new DataChannel.Buffer(ByteBuffer.wrap(data), true)); }

        @Override public void close() {
            peers.remove(id);
            synchronized (attached) {
                for (int i = 0; i < attached.size(); i++) { try { attached.get(i).removeSink(sinkRefs.get(i)); } catch (Throwable ignored) { } }
            }
            try { dc.unregisterObserver(); dc.close(); dc.dispose(); } catch (Throwable ignored) { }
            try { pc.close(); pc.dispose(); } catch (Throwable ignored) { }
        }
    }

    /** SdpObserver with empty defaults. */
    private abstract static class Obs implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription d) { }
        @Override public void onSetSuccess() { }
        @Override public void onCreateFailure(String e) { }
        @Override public void onSetFailure(String e) { }
    }
}
