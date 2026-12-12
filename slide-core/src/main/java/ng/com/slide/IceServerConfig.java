package ng.com.slide;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** STUN/TURN server handed out by the Slide server when you join. */
public final class IceServerConfig {
    public final List<String> urls;
    public final String username;   // may be null
    public final String credential; // may be null
    public IceServerConfig(List<String> urls, String username, String credential) {
        this.urls = Collections.unmodifiableList(new ArrayList<>(urls));
        this.username = username;
        this.credential = credential;
    }
}
