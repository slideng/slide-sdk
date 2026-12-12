package ng.com.slide;

import org.json.JSONObject;

/** Someone in the room. Fields are updated live; read them from any thread. */
public final class Participant {
    private final String id;
    private final String name;
    private volatile boolean muted, hand, cam, sharing;

    Participant(String id, String name) { this.id = id; this.name = name; }

    public String getId() { return id; }
    public String getName() { return name; }
    public boolean isMuted() { return muted; }
    public boolean isHandRaised() { return hand; }
    public boolean isCameraOn() { return cam; }
    public boolean isSharingScreen() { return sharing; }

    void setMuted(boolean v) { muted = v; }
    void setHand(boolean v) { hand = v; }
    void setCam(boolean v) { cam = v; }
    void setSharing(boolean v) { sharing = v; }

    void update(JSONObject o) {
        muted = o.optBoolean("muted"); hand = o.optBoolean("hand");
        cam = o.optBoolean("cam"); sharing = o.optBoolean("sharing");
    }

    @Override public String toString() { return name + " (" + id + ")"; }
}
