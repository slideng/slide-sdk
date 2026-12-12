package ng.com.slide;

/** A chat line. {@code mine} is true for messages you sent (the server echoes them back). */
public final class ChatMessage {
    public final String senderId, senderName, text;
    public final long timestamp;
    public final boolean mine;
    public ChatMessage(String senderId, String senderName, String text, long timestamp, boolean mine) {
        this.senderId = senderId; this.senderName = senderName; this.text = text; this.timestamp = timestamp; this.mine = mine;
    }
}
