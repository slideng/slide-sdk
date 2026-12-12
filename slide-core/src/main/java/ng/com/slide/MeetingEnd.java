package ng.com.slide;

/** Outcome of a meeting ending. For the host, this arrives after the AI notes were written and emailed. */
public final class MeetingEnd {
    public final boolean ok, notesSent, guest;
    public final String to, reason;
    public MeetingEnd(boolean ok, boolean notesSent, String to, String reason, boolean guest) {
        this.ok = ok; this.notesSent = notesSent; this.to = to == null ? "" : to; this.reason = reason == null ? "" : reason; this.guest = guest;
    }
    /** A human readable one-liner, same wording as the web app. */
    public String message() {
        if (guest) return "The host ended this meeting.";
        if (notesSent) return "Notes emailed to " + to;
        switch (reason) {
            case "no-organizer-email": return "Meeting ended. No organizer email was set, so nothing was sent";
            case "smtp-not-configured": return "Meeting ended. The email server is not set up";
            case "smtp-send-failed": return "Meeting ended, but the email could not be sent";
            case "recipient-rejected": return "Meeting ended, but the email address was rejected";
            default: return "Meeting ended";
        }
    }
}
