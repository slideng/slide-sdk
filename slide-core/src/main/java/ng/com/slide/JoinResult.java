package ng.com.slide;

import java.util.Collections;
import java.util.List;

/** Returned by {@link SlideClient#join}. */
public final class JoinResult {
    public final String myId, hostId;
    /** People already in the room when you joined (not including you). */
    public final List<Participant> peers;
    JoinResult(String myId, String hostId, List<Participant> peers) {
        this.myId = myId; this.hostId = hostId; this.peers = Collections.unmodifiableList(peers);
    }
    public boolean isHost() { return myId != null && myId.equals(hostId); }
}
