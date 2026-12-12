package ng.com.slide;

/**
 * Events from a {@link SlideClient}. Every method has an empty default, override what you need.
 * Callbacks arrive on SDK background threads: use {@link ListenerDispatcher#wrap} (or {@code SlideSwing.onEdt} /
 * {@code SlideAndroid.onMainThread}) to get them on your UI thread.
 */
public interface SlideListener {
    default void onParticipantJoined(Participant p) { }
    default void onParticipantLeft(String id, String name) { }
    /** Mute / hand / camera / screen-share state of someone changed. */
    default void onParticipantState(Participant p) { }
    default void onHostChanged(String hostId) { }
    default void onChat(ChatMessage message) { }
    default void onFileProgress(String peerId, String senderName, String fileName, int percent) { }
    default void onFileReceived(String peerId, String senderName, String fileName, String mime, byte[] data) { }
    default void onPeerConnectionState(String peerId, ConnectionState state) { }
    /** The host muted everyone. You are already muted; unmute when ready. */
    default void onForceMute(String by) { }
    /** You tried to share your screen while someone else was sharing. Sharing was stopped. */
    default void onShareDenied(String by) { }
    default void onMeetingEnding() { }
    /** The meeting is over; the client closes itself shortly after this returns. */
    default void onMeetingEnded(MeetingEnd end) { }
    default void onDisconnected(String reason) { }
    default void onError(String message) { }
}
