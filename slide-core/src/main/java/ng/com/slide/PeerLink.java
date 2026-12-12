package ng.com.slide;

import ng.com.slide.media.IceCandidateInfo;
import ng.com.slide.media.MediaEngine;
import ng.com.slide.media.RtcPeer;
import ng.com.slide.media.RtcPeerEvents;
import ng.com.slide.media.Sdp;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Link to one remote participant: "perfect negotiation" (same rules as the web app), ICE restarts and
 * the file-transfer protocol on the data channel. All WebRTC work runs on one serial thread per peer.
 */
final class PeerLink implements RtcPeerEvents {
    private interface Task { void run() throws Exception; }

    private static final class Rx {
        final String name, type; final int size; final ByteArrayOutputStream data; int lastPct = -1;
        Rx(String name, String type, int size) { this.name = name; this.type = type; this.size = size; data = new ByteArrayOutputStream(Math.min(size, 1 << 20)); }
    }

    private final SlideClient c;
    final String id;
    private final String name;
    private final boolean polite;
    private final ExecutorService serial;
    private volatile RtcPeer peer;
    private volatile boolean negotiated, making, ignore, remoteSet, needAgain, closed;
    private volatile ConnectionState state = ConnectionState.NEW;
    private volatile ScheduledFuture<?> retry;
    private final List<IceCandidateInfo> pending = new ArrayList<>();
    private Rx rx;

    PeerLink(SlideClient c, String id, String name, boolean polite, boolean initiator, final MediaEngine engine) {
        this.c = c; this.id = id; this.name = name; this.polite = polite; this.negotiated = initiator; // the newcomer makes the first offer
        serial = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "slide-peer-" + id); t.setDaemon(true); return t; });
        serial.execute(() -> {
            try {
                RtcPeer p = engine.createPeer(id, this);
                peer = p;
                if (closed) p.close();
            } catch (Throwable e) { c.fail("Could not connect to " + name + ": " + e.getMessage()); }
        });
    }

    private void run(final Task t) {
        if (closed) return;
        try {
            serial.execute(() -> {
                if (closed) return;
                try { t.run(); } catch (Throwable e) { if (!closed) c.fail("Connection problem with " + name + ": " + e.getMessage()); }
            });
        } catch (RuntimeException ignored) { /* executor shut down */ }
    }

    private static <T> T get(CompletableFuture<T> f) throws Exception {
        try { return f.get(20, TimeUnit.SECONDS); }
        catch (ExecutionException e) { throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e; }
    }

    // ---- negotiation (perfect negotiation, as in the web client)

    @Override public void onNegotiationNeeded() {
        if (!negotiated) return;
        run(this::negotiate);
    }

    private void negotiate() throws Exception {
        RtcPeer p = peer;
        if (!p.isStable()) { needAgain = true; return; }
        needAgain = false; making = true;
        try { c.signal("offer", id, get(p.createOffer())); }
        finally { making = false; }
    }

    void onOffer(final Sdp offer) {
        run(() -> {
            RtcPeer p = peer;
            ignore = !polite && (making || !p.isStable());
            if (ignore) return;
            Sdp answer = get(p.acceptOffer(offer));
            remoteSet = true; flush(p);
            negotiated = true; // from now on this side may also start renegotiations
            c.signal("answer", id, answer);
            if (needAgain) negotiate();
        });
    }

    void onAnswer(final Sdp answer) {
        run(() -> {
            RtcPeer p = peer;
            if (p.isStable()) return;
            get(p.acceptAnswer(answer));
            remoteSet = true; flush(p);
            if (needAgain) negotiate();
        });
    }

    void onCandidate(final IceCandidateInfo ci) {
        run(() -> {
            if (!remoteSet) { pending.add(ci); return; }
            peer.addIceCandidate(ci);
        });
    }

    private void flush(RtcPeer p) {
        for (IceCandidateInfo ci : pending) p.addIceCandidate(ci);
        pending.clear();
    }

    @Override public void onIceCandidate(IceCandidateInfo candidate) { c.signalCandidate(id, candidate); }

    @Override public void onConnectionState(ConnectionState s) {
        state = s;
        c.listener().onPeerConnectionState(id, s);
        ScheduledFuture<?> r = retry; if (r != null) r.cancel(false);
        if (s == ConnectionState.DISCONNECTED) {
            retry = c.schedule(() -> run(() -> { if (state == ConnectionState.DISCONNECTED) peer.restartIce(); }), 4000);
        } else if (s == ConnectionState.FAILED) {
            run(() -> peer.restartIce());
        }
    }

    // ---- data channel: files + "meeting-end"

    boolean isOpen() { RtcPeer p = peer; return p != null && p.isChannelOpen(); }
    long buffered() { RtcPeer p = peer; return p == null ? 0 : p.channelBufferedAmount(); }
    void sendText(String s) { RtcPeer p = peer; if (p != null) p.sendText(s); }
    void sendBinary(byte[] b) { RtcPeer p = peer; if (p != null) p.sendBinary(b); }

    @Override public void onChannelText(String text) {
        JSONObject m;
        try { m = new JSONObject(text); } catch (Exception e) { return; }
        String t = m.optString("t");
        if ("meta".equals(t)) {
            long size = m.optLong("size");
            if (size > 0 && size <= SlideClient.MAX_FILE) {
                String fn = m.optString("name", "file").replaceAll("[\\\\/\\u0000-\\u001f]", "_");
                if (fn.length() > 120) fn = fn.substring(0, 120);
                rx = new Rx(fn, m.optString("type", ""), (int) size);
            } else rx = null;
        } else if ("meeting-end".equals(t)) {
            c.onPeerMeetingEnd(id);
        } else if ("end".equals(t) && rx != null) {
            Rx r = rx; rx = null;
            c.listener().onFileProgress(id, name, r.name, 100);
            c.listener().onFileReceived(id, name, r.name, r.type, r.data.toByteArray());
        }
    }

    @Override public void onChannelBinary(byte[] b) {
        Rx r = rx;
        if (r == null || r.data.size() + b.length > r.size) return;
        r.data.write(b, 0, b.length);
        int pct = (int) ((long) r.data.size() * 100 / r.size);
        if (pct != r.lastPct && pct < 100) { r.lastPct = pct; c.listener().onFileProgress(id, name, r.name, pct); }
    }

    void close() {
        closed = true;
        ScheduledFuture<?> r = retry; if (r != null) r.cancel(false);
        RtcPeer p = peer;
        if (p != null) { try { p.close(); } catch (Throwable ignored) { } }
        serial.shutdownNow();
    }
}
