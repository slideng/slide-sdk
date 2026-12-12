package ng.com.slide.media;

public final class IceCandidateInfo {
    public final String candidate, sdpMid;
    public final int sdpMLineIndex;
    public IceCandidateInfo(String candidate, String sdpMid, int sdpMLineIndex) {
        this.candidate = candidate; this.sdpMid = sdpMid; this.sdpMLineIndex = sdpMLineIndex;
    }
}
