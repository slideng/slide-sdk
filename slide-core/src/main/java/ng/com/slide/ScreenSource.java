package ng.com.slide;

/** A screen (or the whole device) that can be shared. */
public final class ScreenSource {
    public final String id;
    public final String title;
    public ScreenSource(String id, String title) { this.id = id; this.title = title; }
    @Override public String toString() { return title; }
}
