package ng.com.slide.desktop;

import dev.onvoid.webrtc.CreateSessionDescriptionObserver;
import dev.onvoid.webrtc.PeerConnectionFactory;
import dev.onvoid.webrtc.PeerConnectionObserver;
import dev.onvoid.webrtc.RTCAnswerOptions;
import dev.onvoid.webrtc.RTCConfiguration;
import dev.onvoid.webrtc.RTCDataChannel;
import dev.onvoid.webrtc.RTCDataChannelBuffer;
import dev.onvoid.webrtc.RTCDataChannelInit;
import dev.onvoid.webrtc.RTCDataChannelObserver;
import dev.onvoid.webrtc.RTCDataChannelState;
import dev.onvoid.webrtc.RTCIceCandidate;
import dev.onvoid.webrtc.RTCIceServer;
import dev.onvoid.webrtc.RTCOfferOptions;
import dev.onvoid.webrtc.RTCPeerConnection;
import dev.onvoid.webrtc.RTCPeerConnectionState;
import dev.onvoid.webrtc.RTCRtpTransceiver;
import dev.onvoid.webrtc.RTCSdpType;
import dev.onvoid.webrtc.RTCSessionDescription;
import dev.onvoid.webrtc.RTCSignalingState;
import dev.onvoid.webrtc.SetSessionDescriptionObserver;
import dev.onvoid.webrtc.media.MediaDevices;
import dev.onvoid.webrtc.media.MediaStreamTrack;
import dev.onvoid.webrtc.media.audio.AudioOptions;
import dev.onvoid.webrtc.media.audio.AudioTrack;
import dev.onvoid.webrtc.media.audio.AudioTrackSource;
import dev.onvoid.webrtc.media.video.I420Buffer;
import dev.onvoid.webrtc.media.video.VideoCaptureCapability;
import dev.onvoid.webrtc.media.video.VideoDesktopSource;
import dev.onvoid.webrtc.media.video.VideoDevice;
import dev.onvoid.webrtc.media.video.VideoDeviceSource;
import dev.onvoid.webrtc.media.video.VideoFrame;
import dev.onvoid.webrtc.media.video.VideoTrack;
import dev.onvoid.webrtc.media.video.VideoTrackSink;
import dev.onvoid.webrtc.media.video.desktop.DesktopSource;
import dev.onvoid.webrtc.media.video.desktop.ScreenCapturer;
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

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * {@link MediaEngine} for desktop JVMs (Windows, macOS, Linux) on top of webrtc-java.
 * Video is delivered as {@link BufferedImage}s: attach a {@link VideoPanel} (or any {@code Consumer<BufferedImage>}).
 */
public final class DesktopMediaEngine implements MediaEngine {
    private PeerConnectionFactory factory;
    private AudioTrackSource audioSource;
    private AudioTrack audioTrack;
    private VideoDeviceSource camSource;
    private VideoTrack camTrack;
    private VideoDesktopSource screenSource;
    private VideoTrack screenTrack;
    private RTCConfiguration rtc;
    private int cameraIndex;
    private volatile boolean closed;
    private final PcmSource pcm = new JavaSoundPcmSource();
    private final Map<String, DesktopPeer> peers = new ConcurrentHashMap<>();
    private final Map<String, Consumer<BufferedImage>> sinks = new ConcurrentHashMap<>();
    private final Map<String, long[]> lastFrame = new ConcurrentHashMap<>();

    // ------------------------------------------------------------ video sinks and devices

    /** Receive another participant's camera or screen. May be set before they appear. Pass null to detach. */
    public void setRemoteVideoSink(String peerId, VideoKind kind, Consumer<BufferedImage> sink) { setSink(peerId + "|" + kind, sink); }

    /** Your own camera preview (not mirrored; use {@code VideoPanel.setMirror(true)}). */
    public void setLocalCameraSink(Consumer<BufferedImage> sink) { setSink("local|CAMERA", sink); }

    private void setSink(String key, Consumer<BufferedImage> sink) { if (sink == null) sinks.remove(key); else sinks.put(key, sink); }

    /** Names of the cameras found on this machine. */
    public List<String> cameraNames() {
        List<String> out = new ArrayList<>();
        for (VideoDevice d : MediaDevices.getVideoCaptureDevices()) out.add(d.getName());
        return out;
    }

    /** Which camera to use the next time the camera is turned on (index into {@link #cameraNames()}). */
    public void setCameraIndex(int index) { cameraIndex = Math.max(0, index); }

    private void deliver(String key, VideoFrame frame, long minIntervalMs) {
        Consumer<BufferedImage> s = sinks.get(key);
        if (s == null) return;
        long now = System.currentTimeMillis();
        long[] last = lastFrame.computeIfAbsent(key, k -> new long[1]);
        if (now - last[0] < minIntervalMs) return;
        last[0] = now;
        try { s.accept(toImage(frame)); } catch (Throwable ignored) { }
    }

    private static BufferedImage toImage(VideoFrame frame) {
        I420Buffer i420 = frame.buffer.toI420();
        try {
            int w = i420.getWidth(), h = i420.getHeight();
            ByteBuffer yb = i420.getDataY(), ub = i420.getDataU(), vb = i420.getDataV();
            int sy = i420.getStrideY(), su = i420.getStrideU(), sv = i420.getStrideV();
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            int[] px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            for (int j = 0; j < h; j++) {
                for (int i = 0; i < w; i++) {
                    int y = (yb.get(j * sy + i) & 0xff) - 16;
                    int u = (ub.get((j >> 1) * su + (i >> 1)) & 0xff) - 128;
                    int v = (vb.get((j >> 1) * sv + (i >> 1)) & 0xff) - 128;
                    int c = 298 * y;
                    int r = clamp((c + 409 * v + 128) >> 8), g = clamp((c - 100 * u - 208 * v + 128) >> 8), b = clamp((c + 516 * u + 128) >> 8);
                    px[j * w + i] = (r << 16) | (g << 8) | b;
                }
            }
            return img;
        } finally { i420.release(); }
    }
    private static int clamp(int x) { return x < 0 ? 0 : Math.min(x, 255); }

    // ------------------------------------------------------------ MediaEngine

    @Override public void initialize(List<IceServerConfig> iceServers) {
        factory = new PeerConnectionFactory();
        AudioOptions ao = new AudioOptions();
        ao.echoCancellation = true; ao.noiseSuppression = true; ao.autoGainControl = true;
        audioSource = factory.createAudioSource(ao);
        audioTrack = factory.createAudioTrack("mic", audioSource);
        // Both video slots exist from the start (idle until the camera / a share is started), exactly like the web page.
        try {
            camSource = new VideoDeviceSource();
            camTrack = factory.createVideoTrack("cam", camSource);
            camTrack.addSink(f -> deliver("local|CAMERA", f, 40));
            screenSource = new VideoDesktopSource();
            screenTrack = factory.createVideoTrack("screen", screenSource);
        } catch (Throwable e) {
            camSource = null; camTrack = null; screenSource = null; screenTrack = null; // audio only
        }
        rtc = new RTCConfiguration();
        for (IceServerConfig s : iceServers) {
            RTCIceServer srv = new RTCIceServer();
            srv.urls.addAll(s.urls);
            if (s.username != null) srv.username = s.username;
            if (s.credential != null) srv.password = s.credential; // the server's "credential" is the TURN password
            rtc.iceServers.add(srv);
        }
    }

    @Override public RtcPeer createPeer(String remoteId, RtcPeerEvents events) {
        DesktopPeer p = new DesktopPeer(remoteId, events);
        peers.put(remoteId, p);
        return p;
    }

    @Override public void setMicEnabled(boolean enabled) { if (audioTrack != null) audioTrack.setEnabled(enabled); }

    @Override public void setCameraEnabled(boolean on) {
        if (camSource == null) throw new SlideException("Video is not available on this device.");
        if (on) {
            List<VideoDevice> devices = MediaDevices.getVideoCaptureDevices();
            if (devices.isEmpty()) throw new SlideException("No camera was found.");
            camSource.setVideoCaptureDevice(devices.get(Math.min(cameraIndex, devices.size() - 1)));
            camSource.setVideoCaptureCapability(new VideoCaptureCapability(640, 480, 24));
            camSource.start();
        } else camSource.stop();
    }

    @Override public List<ScreenSource> screenSources() {
        List<ScreenSource> out = new ArrayList<>();
        try {
            ScreenCapturer c = new ScreenCapturer();
            for (DesktopSource s : c.getDesktopSources()) out.add(new ScreenSource(String.valueOf(s.id), s.title));
            c.dispose();
        } catch (Throwable ignored) { }
        return out;
    }

    @Override public void startScreenShare(String sourceId) {
        if (screenSource == null) throw new SlideException("Screen sharing is not available on this device.");
        screenSource.setSourceId(Long.parseLong(sourceId), false);
        screenSource.setFrameRate(15);
        screenSource.setMaxFrameSize(1920, 1080);
        screenSource.start();
    }

    @Override public void stopScreenShare() { try { if (screenSource != null) screenSource.stop(); } catch (Throwable ignored) { } }

    @Override public PcmSource pcmSource() { return pcm; }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        pcm.stop();
        for (DesktopPeer p : peers.values()) p.close();
        peers.clear();
        try { if (camSource != null) camSource.stop(); } catch (Throwable ignored) { }
        try { if (screenSource != null) screenSource.stop(); } catch (Throwable ignored) { }
        for (Object o : new Object[]{audioTrack, camTrack, screenTrack, audioSource, camSource, screenSource, factory}) dispose(o);
    }

    private static void dispose(Object o) { // reflection keeps this independent of small API differences between webrtc-java versions
        if (o == null) return;
        try { o.getClass().getMethod("dispose").invoke(o); } catch (Throwable ignored) { }
    }

    // ------------------------------------------------------------ one peer connection

    private final class DesktopPeer implements RtcPeer, PeerConnectionObserver {
        private final String id;
        private final RtcPeerEvents ev;
        private final RTCPeerConnection pc;
        private final RTCDataChannel dc;
        private final List<VideoTrack> attached = Collections.synchronizedList(new ArrayList<VideoTrack>());
        private final List<VideoTrackSink> sinkRefs = Collections.synchronizedList(new ArrayList<VideoTrackSink>());

        DesktopPeer(String id, RtcPeerEvents ev) {
            this.id = id; this.ev = ev;
            pc = factory.createPeerConnection(rtc, this);
            List<String> stream = Collections.singletonList("slide");
            // Fixed slots, in the same order as the web page: audio, camera, screen
            pc.addTrack(audioTrack, stream);
            if (camTrack != null) pc.addTrack(camTrack, stream);
            if (screenTrack != null) pc.addTrack(screenTrack, stream);
            RTCDataChannelInit init = new RTCDataChannelInit();
            init.ordered = true; init.negotiated = true; init.id = 1;
            dc = pc.createDataChannel("files", init);
            dc.registerObserver(new RTCDataChannelObserver() {
                @Override public void onBufferedAmountChange(long previous) { }
                @Override public void onStateChange() { }
                @Override public void onMessage(RTCDataChannelBuffer b) {
                    ByteBuffer d = b.data;
                    byte[] bytes = new byte[d.remaining()];
                    d.get(bytes);
                    if (b.binary) DesktopPeer.this.ev.onChannelBinary(bytes);
                    else DesktopPeer.this.ev.onChannelText(new String(bytes, StandardCharsets.UTF_8));
                }
            });
        }

        // ---- observer
        @Override public void onRenegotiationNeeded() { ev.onNegotiationNeeded(); }

        @Override public void onIceCandidate(RTCIceCandidate c) { ev.onIceCandidate(new IceCandidateInfo(c.sdp, c.sdpMid, c.sdpMLineIndex)); }

        @Override public void onConnectionChange(RTCPeerConnectionState s) {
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

        @Override public void onTrack(RTCRtpTransceiver t) {
            MediaStreamTrack tr = t.getReceiver().getTrack();
            if (!(tr instanceof VideoTrack)) return;
            // first video slot = camera, second = screen (same order on both sides)
            int slot = 0;
            for (RTCRtpTransceiver x : pc.getTransceivers()) {
                MediaStreamTrack xt = x.getReceiver().getTrack();
                if (xt == null || !MediaStreamTrack.VIDEO_TRACK_KIND.equals(xt.getKind())) continue;
                if (xt.getId().equals(tr.getId())) break;
                slot++;
            }
            final VideoKind kind = slot == 0 ? VideoKind.CAMERA : VideoKind.SCREEN;
            final String key = id + "|" + kind;
            final long gap = kind == VideoKind.CAMERA ? 40 : 66;
            VideoTrackSink sink = f -> deliver(key, f, gap);
            VideoTrack vt = (VideoTrack) tr;
            vt.addSink(sink);
            attached.add(vt); sinkRefs.add(sink);
        }

        // ---- RtcPeer
        @Override public CompletableFuture<Sdp> createOffer() {
            final CompletableFuture<Sdp> f = new CompletableFuture<>();
            pc.createOffer(new RTCOfferOptions(), new CreateSessionDescriptionObserver() {
                @Override public void onSuccess(final RTCSessionDescription d) {
                    setLocal(d).whenComplete((v, e) -> { if (e != null) f.completeExceptionally(e); else f.complete(new Sdp("offer", d.sdp)); });
                }
                @Override public void onFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            });
            return f;
        }

        @Override public CompletableFuture<Sdp> acceptOffer(final Sdp offer) {
            CompletableFuture<Void> pre = pc.getSignalingState() == RTCSignalingState.HAVE_LOCAL_OFFER
                    ? setLocal(new RTCSessionDescription(RTCSdpType.ROLLBACK, ""))
                    : CompletableFuture.<Void>completedFuture(null);
            return pre.thenCompose(v -> setRemote(new RTCSessionDescription(RTCSdpType.OFFER, offer.sdp)))
                    .thenCompose(v -> createAnswer())
                    .thenCompose(d -> setLocal(d).thenApply(v -> new Sdp("answer", d.sdp)));
        }

        @Override public CompletableFuture<Void> acceptAnswer(Sdp answer) { return setRemote(new RTCSessionDescription(RTCSdpType.ANSWER, answer.sdp)); }

        private CompletableFuture<RTCSessionDescription> createAnswer() {
            final CompletableFuture<RTCSessionDescription> f = new CompletableFuture<>();
            pc.createAnswer(new RTCAnswerOptions(), new CreateSessionDescriptionObserver() {
                @Override public void onSuccess(RTCSessionDescription d) { f.complete(d); }
                @Override public void onFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            });
            return f;
        }

        private CompletableFuture<Void> setLocal(RTCSessionDescription d) {
            final CompletableFuture<Void> f = new CompletableFuture<>();
            pc.setLocalDescription(d, new SetSessionDescriptionObserver() {
                @Override public void onSuccess() { f.complete(null); }
                @Override public void onFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            });
            return f;
        }

        private CompletableFuture<Void> setRemote(RTCSessionDescription d) {
            final CompletableFuture<Void> f = new CompletableFuture<>();
            pc.setRemoteDescription(d, new SetSessionDescriptionObserver() {
                @Override public void onSuccess() { f.complete(null); }
                @Override public void onFailure(String err) { f.completeExceptionally(new SlideException(err)); }
            });
            return f;
        }

        @Override public void addIceCandidate(IceCandidateInfo c) {
            try { pc.addIceCandidate(new RTCIceCandidate(c.sdpMid, c.sdpMLineIndex, c.candidate)); } catch (Throwable ignored) { }
        }
        @Override public boolean isStable() { return pc.getSignalingState() == RTCSignalingState.STABLE; }
        @Override public void restartIce() { pc.restartIce(); }
        @Override public boolean isChannelOpen() { return dc.getState() == RTCDataChannelState.OPEN; }
        @Override public long channelBufferedAmount() { return dc.getBufferedAmount(); }
        @Override public void sendText(String text) { send(text.getBytes(StandardCharsets.UTF_8), false); }
        @Override public void sendBinary(byte[] data) { send(data, true); }
        private void send(byte[] b, boolean binary) {
            try { dc.send(new RTCDataChannelBuffer(ByteBuffer.wrap(b), binary)); } catch (Exception e) { throw new SlideException("Send failed: " + e.getMessage(), e); }
        }

        @Override public void close() {
            peers.remove(id);
            synchronized (attached) {
                for (int i = 0; i < attached.size(); i++) { try { attached.get(i).removeSink(sinkRefs.get(i)); } catch (Throwable ignored) { } }
            }
            try { dc.unregisterObserver(); dc.close(); } catch (Throwable ignored) { }
            try { pc.close(); } catch (Throwable ignored) { }
        }
    }
}
