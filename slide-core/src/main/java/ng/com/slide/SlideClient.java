package ng.com.slide;

import io.socket.client.Ack;
import io.socket.client.IO;
import io.socket.client.Socket;
import ng.com.slide.media.IceCandidateInfo;
import ng.com.slide.media.MediaEngine;
import ng.com.slide.media.PcmSource;
import ng.com.slide.media.Sdp;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.regex.Pattern;

/**
 * One seat in one Slide room (https://slide.com.ng). Works against the same server as the web page, so web, Swing
 * and Android participants can share a room.
 *
 * <pre>{@code
 * SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine, listener);
 * client.join("weekly-sync", "Ada", "ada@example.com").get();
 * }</pre>
 *
 * A client is single-use: after {@link #leave()}, {@link #close()} or the end of the meeting, create a new one.
 * Closing the client also closes the {@link MediaEngine} you gave it. Methods may be called from any thread.
 */
public final class SlideClient implements AutoCloseable {
    public static final String DEFAULT_SERVER = "https://slide.com.ng";
    static final int MAX_FILE = 25 * 1024 * 1024;
    private static final int CHUNK = 16384;
    private static final Pattern ROOM = Pattern.compile("^[a-z0-9-]{3,40}$");

    private final String serverUrl;
    private final MediaEngine engine;
    private final SlideListener ev;
    private final ScheduledThreadPoolExecutor pool;
    private final ExecutorService io = Executors.newCachedThreadPool(r -> { Thread t = new Thread(r, "slide-io"); t.setDaemon(true); return t; });
    private final Map<String, PeerLink> links = new ConcurrentHashMap<>();
    private final Map<String, Participant> people = new ConcurrentHashMap<>();
    private final AtomicBoolean endDone = new AtomicBoolean();

    private Socket socket;
    private NotesRecorder recorder;
    private volatile Participant self;
    private volatile String myId, hostId, roomId, myName;
    private volatile boolean muted, hand, cam, sharing, joined, closed, notes = true;
    private volatile CompletableFuture<MeetingEnd> endFuture;

    public SlideClient(String serverUrl, MediaEngine engine, SlideListener listener) {
        this.serverUrl = (serverUrl == null || serverUrl.trim().isEmpty() ? DEFAULT_SERVER : serverUrl.trim()).replaceAll("/+$", "");
        this.engine = engine;
        this.ev = listener == null ? new SlideListener() { } : listener;
        pool = new ScheduledThreadPoolExecutor(2, r -> { Thread t = new Thread(r, "slide-core"); t.setDaemon(true); return t; });
        pool.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    // ------------------------------------------------------------ static helpers

    private static final String SLUG = "abcdefghjkmnpqrstuvwxyz23456789";
    /** A fresh room code like "5bg-2bga-vsc" (same format as the web app's "New room"). */
    public static String newRoomCode() {
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        int[] parts = {3, 4, 3};
        for (int p = 0; p < parts.length; p++) {
            if (p > 0) sb.append('-');
            for (int i = 0; i < parts[p]; i++) sb.append(SLUG.charAt(r.nextInt(SLUG.length())));
        }
        return sb.toString();
    }
    public static String inviteLink(String serverUrl, String room) {
        return serverUrl.replaceAll("/+$", "") + "/meet/" + room.trim().toLowerCase(Locale.ROOT);
    }
    public static boolean isValidRoomCode(String code) { return code != null && ROOM.matcher(code.trim().toLowerCase(Locale.ROOT)).matches(); }

    // ------------------------------------------------------------ joining

    /** AI meeting notes: send microphone clips to the server. On by default; call before {@link #join}. */
    public void setNotesEnabled(boolean on) { notes = on; }

    /**
     * Joins (or creates) a room. The {@code email} is optional: the room creator's address receives the AI notes
     * when the meeting ends. The microphone must already be permitted by your platform.
     */
    public CompletableFuture<JoinResult> join(String room, String name, String email) {
        final CompletableFuture<JoinResult> result = new CompletableFuture<>();
        String code = room == null ? "" : room.trim().toLowerCase(Locale.ROOT);
        String nm = name == null ? "" : name.trim();
        if (nm.isEmpty()) { result.completeExceptionally(new SlideException("Enter a name so others know who you are.")); return result; }
        if (!ROOM.matcher(code).matches()) { result.completeExceptionally(new SlideException("Room codes use 3–40 letters, numbers or dashes.")); return result; }
        synchronized (this) {
            if (socket != null || closed) { result.completeExceptionally(new SlideException("This client was already used. Create a new SlideClient.")); return result; }
            roomId = code; myName = nm.length() > 24 ? nm.substring(0, 24) : nm;
            try {
                IO.Options o = new IO.Options();
                o.reconnection = false; o.forceNew = true;
                socket = IO.socket(URI.create(serverUrl), o);
            } catch (Exception e) { result.completeExceptionally(e); return result; }
        }
        final String mail = email == null ? "" : email.trim();
        bind();
        socket.on(Socket.EVENT_CONNECT, a -> doJoin(mail, result));
        socket.on(Socket.EVENT_CONNECT_ERROR, a -> {
            if (!result.isDone()) { result.completeExceptionally(new SlideException("Can't reach the Slide server.")); close(); }
            else if (!closed && !endDone.get()) ev.onDisconnected("Connection problem.");
        });
        socket.on(Socket.EVENT_DISCONNECT, a -> { if (joined && !closed && !endDone.get()) ev.onDisconnected("Disconnected from the server."); });
        socket.connect();
        return result;
    }

    private void doJoin(String email, final CompletableFuture<JoinResult> result) {
        if (joined) return;
        JSONObject req = new JSONObject().put("roomId", roomId).put("name", myName).put("email", email);
        socket.emit("join-room", req, (Ack) a -> {
            try {
                JSONObject res = obj(a);
                if (res.has("error")) { result.completeExceptionally(new SlideException(res.optString("error"))); close(); return; }
                engine.initialize(parseIce(res.optJSONArray("iceServers")));
                myId = res.getString("id");
                hostId = res.isNull("host") ? null : res.optString("host");
                self = new Participant(myId, myName);
                joined = true;
                List<Participant> peers = new ArrayList<>();
                JSONArray arr = res.getJSONArray("peers");
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    Participant p = new Participant(o.getString("id"), o.optString("name", "Guest"));
                    p.update(o); people.put(p.getId(), p); peers.add(p);
                    link(p, true);
                }
                if (notes) {
                    PcmSource src = engine.pcmSource();
                    if (src != null) {
                        recorder = new NotesRecorder(src, wav -> io.execute(() -> emitAudio(wav)), () -> muted, ev::onError);
                        recorder.start();
                    }
                }
                result.complete(new JoinResult(myId, hostId, peers));
            } catch (Throwable e) {
                result.completeExceptionally(new SlideException("Could not join: " + e.getMessage(), e));
                close();
            }
        });
    }

    private static List<IceServerConfig> parseIce(JSONArray arr) {
        List<IceServerConfig> out = new ArrayList<>();
        if (arr == null) { out.add(new IceServerConfig(Collections.singletonList("stun:stun.l.google.com:19302"), null, null)); return out; }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            Object urls = s.opt("urls");
            List<String> u = new ArrayList<>();
            if (urls instanceof JSONArray) { JSONArray ja = (JSONArray) urls; for (int k = 0; k < ja.length(); k++) u.add(ja.optString(k)); }
            else if (urls != null) u.add(String.valueOf(urls));
            out.add(new IceServerConfig(u, s.has("username") ? s.optString("username") : null, s.has("credential") ? s.optString("credential") : null));
        }
        return out;
    }

    private void link(Participant p, boolean initiator) {
        PeerLink old = links.remove(p.getId()); if (old != null) old.close();
        boolean polite = myId.compareTo(p.getId()) > 0; // same rule as the web page
        links.put(p.getId(), new PeerLink(this, p.getId(), p.getName(), polite, initiator, engine));
    }

    // ------------------------------------------------------------ state and controls

    public String myId() { return myId; }
    public Participant self() { return self; }
    public String roomId() { return roomId; }
    public String hostId() { return hostId; }
    public boolean isHost() { return myId != null && myId.equals(hostId); }
    public boolean isMuted() { return muted; }
    public boolean isHandRaised() { return hand; }
    public boolean isCameraOn() { return cam; }
    public boolean isSharing() { return sharing; }
    /** Everyone else in the room (use {@link #self()} for you). */
    public List<Participant> participants() { return new ArrayList<>(people.values()); }
    /** Link others can open (the web app) or pass to {@code join}. */
    public String inviteLink() { return inviteLink(serverUrl, roomId); }

    public void setMuted(boolean m) {
        muted = m;
        if (joined) engine.setMicEnabled(!m);
        if (self != null) self.setMuted(m);
        pushState();
    }

    public void setHandRaised(boolean h) { hand = h; if (self != null) self.setHand(h); pushState(); }

    public void sendChat(String text) {
        if (socket != null && joined && text != null && !text.trim().isEmpty()) socket.emit("chat", text.trim());
    }

    /** Host only: mutes everyone else (they can unmute themselves). */
    public void muteAll() { if (isHost()) socket.emit("host-mute-all"); }

    /** Turns your camera on or off. Returns false (and reports via {@code onError}) if it could not start. */
    public boolean setCameraEnabled(boolean on) {
        if (!joined) return false;
        try { engine.setCameraEnabled(on); }
        catch (Exception e) { ev.onError("Could not " + (on ? "start" : "stop") + " the camera: " + e.getMessage()); return false; }
        cam = on; self.setCam(on); pushState();
        return true;
    }

    public List<ScreenSource> screenSources() { return engine.screenSources(); }

    /** Starts sharing a screen from {@link #screenSources()}. Only one person can share at a time. */
    public boolean startScreenShare(String sourceId) {
        if (!joined) return false;
        for (Participant p : people.values()) if (p.isSharingScreen()) { ev.onShareDenied(p.getName()); return false; }
        try { engine.startScreenShare(sourceId); }
        catch (Exception e) { ev.onError("Could not share the screen: " + e.getMessage()); return false; }
        sharing = true; self.setSharing(true); pushState();
        return true;
    }

    public void stopScreenShare() {
        try { engine.stopScreenShare(); } catch (Exception ignored) { }
        boolean was = sharing;
        sharing = false;
        if (self != null) self.setSharing(false);
        if (was) pushState();
    }

    /**
     * Host only: ends the meeting for everyone. Guests get {@code onMeetingEnding/onMeetingEnded}; the returned future
     * completes for the host once the AI notes have been written and emailed (can take a while).
     */
    public CompletableFuture<MeetingEnd> endMeeting() {
        final CompletableFuture<MeetingEnd> f = new CompletableFuture<>();
        if (!joined || !isHost()) { f.completeExceptionally(new SlideException("Only the host can end the meeting.")); return f; }
        endFuture = f;
        for (PeerLink l : links.values()) { try { l.sendText("{\"t\":\"meeting-end\"}"); } catch (Exception ignored) { } } // reaches guests even if the server is slow
        socket.emit("end-meeting", (Ack) a -> {
            String why = obj(a).optString("reason");
            if ("not-host".equals(why) || "not-in-room".equals(why)) f.completeExceptionally(new SlideException(why));
        });
        pool.schedule(() -> f.complete(new MeetingEnd(false, false, "", "timeout", false)), 60, TimeUnit.SECONDS);
        return f;
    }

    /** Leaves for yourself only. If you are the host, hosting passes to someone else. */
    public void leave() {
        try { if (socket != null && joined) socket.emit("leave-room"); } catch (Exception ignored) { }
        close();
    }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        if (recorder != null) recorder.stop();
        for (PeerLink l : links.values()) l.close();
        links.clear();
        try { engine.close(); } catch (Throwable ignored) { }
        if (socket != null) socket.disconnect();
        io.shutdown();
        pool.shutdown();
    }

    // ------------------------------------------------------------ files

    /** Sends a file (max 25 MB) to everyone connected. Completes with how many people it went to. */
    public CompletableFuture<Integer> sendFile(final File file, final IntConsumer percent) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (file.length() > MAX_FILE) throw new SlideException("Files must be under 25 MB.");
                String mime = URLConnection.guessContentTypeFromName(file.getName());
                return sendBytes(file.getName(), mime == null ? "application/octet-stream" : mime, readAll(file), percent);
            } catch (IOException e) { throw new CompletionException(e); }
        }, io);
    }

    /** Same as {@link #sendFile(File, IntConsumer)} for data you already hold in memory. */
    public CompletableFuture<Integer> sendFile(final String name, final String mime, final byte[] data, final IntConsumer percent) {
        return CompletableFuture.supplyAsync(() -> sendBytes(name, mime, data, percent), io);
    }

    private int sendBytes(String name, String mime, byte[] data, IntConsumer percent) {
        if (!joined) throw new SlideException("Not in a room.");
        if (data.length == 0 || data.length > MAX_FILE) throw new SlideException("Files must be between 1 byte and 25 MB.");
        String fn = name.replaceAll("[\\\\/]", "_");
        shareWithNotes(fn, mime, data);
        List<PeerLink> open = new ArrayList<>();
        for (PeerLink l : links.values()) if (l.isOpen()) open.add(l);
        if (open.isEmpty()) return 0;
        try {
            String meta = new JSONObject().put("t", "meta").put("name", fn).put("size", data.length).put("type", mime).toString();
            for (PeerLink l : open) l.sendText(meta);
            for (int off = 0; off < data.length; off += CHUNK) {
                int end = Math.min(data.length, off + CHUNK);
                byte[] chunk = new byte[end - off];
                System.arraycopy(data, off, chunk, 0, chunk.length);
                for (PeerLink l : open) {
                    while (l.isOpen() && l.buffered() > (1 << 20)) Thread.sleep(5); // back-pressure
                    if (l.isOpen()) l.sendBinary(chunk);
                }
                if (percent != null) percent.accept((int) ((long) end * 100 / data.length));
            }
            for (PeerLink l : open) l.sendText("{\"t\":\"end\"}");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new SlideException("Interrupted"); }
        return open.size();
    }

    private void shareWithNotes(String name, String mime, byte[] data) { // text-like files also feed the AI notes
        if (socket == null || data.length > 4 * 1024 * 1024 || !name.matches("(?i).*\\.(txt|csv|pdf|docx|pptx)$")) return;
        socket.emit("file-for-summary", new JSONObject().put("name", name).put("type", mime).put("data", Base64.getEncoder().encodeToString(data)));
    }

    private static byte[] readAll(File f) throws IOException {
        try (InputStream in = new FileInputStream(f); ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_FILE))) {
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    // ------------------------------------------------------------ server events

    private void bind() {
        socket.on("user-joined", a -> {
            JSONObject o = obj(a);
            Participant p = new Participant(o.optString("id"), o.optString("name", "Guest"));
            people.put(p.getId(), p); link(p, false);
            ev.onParticipantJoined(p);
        });
        socket.on("user-left", a -> {
            String id = obj(a).optString("id");
            PeerLink l = links.remove(id); if (l != null) l.close();
            Participant p = people.remove(id);
            ev.onParticipantLeft(id, p == null ? "Someone" : p.getName());
        });
        socket.on("peer-state", a -> {
            JSONObject o = obj(a);
            Participant p = people.get(o.optString("id"));
            if (p != null) { p.update(o); ev.onParticipantState(p); }
        });
        socket.on("host-changed", a -> { hostId = obj(a).optString("id"); ev.onHostChanged(hostId); });
        socket.on("offer", a -> {
            JSONObject o = obj(a); PeerLink l = links.get(o.optString("sender"));
            JSONObject d = o.optJSONObject("offer");
            if (l != null && d != null) l.onOffer(new Sdp("offer", d.optString("sdp")));
        });
        socket.on("answer", a -> {
            JSONObject o = obj(a); PeerLink l = links.get(o.optString("sender"));
            JSONObject d = o.optJSONObject("answer");
            if (l != null && d != null) l.onAnswer(new Sdp("answer", d.optString("sdp")));
        });
        socket.on("ice-candidate", a -> {
            JSONObject o = obj(a); PeerLink l = links.get(o.optString("sender"));
            JSONObject c = o.optJSONObject("candidate");
            if (l == null || c == null) return;
            String cand = c.optString("candidate");
            if (cand.isEmpty()) return; // end-of-candidates marker
            l.onCandidate(new IceCandidateInfo(cand, c.isNull("sdpMid") ? null : c.optString("sdpMid"), c.optInt("sdpMLineIndex", 0)));
        });
        socket.on("chat", a -> {
            JSONObject o = obj(a);
            String id = o.optString("id");
            ev.onChat(new ChatMessage(id, o.optString("name"), o.optString("text"), o.optLong("ts"), id.equals(myId)));
        });
        socket.on("force-mute", a -> { if (!muted) { setMuted(true); ev.onForceMute(obj(a).optString("by", "The host")); } });
        socket.on("share-denied", a -> { stopScreenShare(); ev.onShareDenied(obj(a).optString("by", "Someone")); });
        socket.on("meeting-ending", a -> ev.onMeetingEnding());
        socket.on("meeting-ended", a -> {
            JSONObject o = obj(a);
            finishEnding(new MeetingEnd(o.optBoolean("ok"), o.optBoolean("notesSent"), o.optString("to"), o.optString("reason"), o.optBoolean("guest")));
        });
    }

    void onPeerMeetingEnd(String peerId) { // only the host's word counts
        if (peerId.equals(hostId)) finishEnding(new MeetingEnd(true, false, "", "", true));
    }

    private void finishEnding(MeetingEnd end) {
        if (!endDone.compareAndSet(false, true)) return;
        CompletableFuture<MeetingEnd> f = endFuture;
        if (f != null) f.complete(end);
        if (recorder != null) recorder.stop();
        ev.onMeetingEnded(end);
        try { pool.schedule(this::close, 1500, TimeUnit.MILLISECONDS); } catch (RuntimeException e) { close(); }
    }

    // ------------------------------------------------------------ used by PeerLink

    SlideListener listener() { return ev; }
    void fail(String message) { ev.onError(message); }
    ScheduledFuture<?> schedule(Runnable r, long ms) { return pool.schedule(r, ms, TimeUnit.MILLISECONDS); }

    void signal(String kind, String target, Sdp d) {
        if (socket == null || closed) return;
        socket.emit(kind, new JSONObject().put("target", target).put(kind, new JSONObject().put("type", kind).put("sdp", d.sdp)));
    }

    void signalCandidate(String target, IceCandidateInfo c) {
        if (socket == null || closed) return;
        JSONObject cand = new JSONObject().put("candidate", c.candidate).put("sdpMid", c.sdpMid == null ? JSONObject.NULL : c.sdpMid).put("sdpMLineIndex", c.sdpMLineIndex);
        socket.emit("ice-candidate", new JSONObject().put("target", target).put("candidate", cand));
    }

    // ------------------------------------------------------------ helpers

    private void pushState() {
        if (socket == null || !joined || closed) return;
        socket.emit("state", new JSONObject().put("muted", muted).put("hand", hand).put("cam", cam).put("sharing", sharing));
    }

    private void emitAudio(byte[] wav) {
        if (socket == null || !joined || closed || endDone.get()) return;
        socket.emit("audio-chunk", new JSONObject().put("audio", Base64.getEncoder().encodeToString(wav)).put("mime", "audio/wav").put("ts", System.currentTimeMillis()));
    }

    private static JSONObject obj(Object[] a) { return a != null && a.length > 0 && a[0] instanceof JSONObject ? (JSONObject) a[0] : new JSONObject(); }
}
