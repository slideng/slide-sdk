package ng.com.slide.media;

/** Session description. {@code type} is "offer" or "answer". */
public final class Sdp {
    public final String type, sdp;
    public Sdp(String type, String sdp) { this.type = type; this.sdp = sdp; }
}
