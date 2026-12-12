package ng.com.slide;

/** Unchecked error raised by the Slide SDK. */
public class SlideException extends RuntimeException {
    public SlideException(String message) { super(message); }
    public SlideException(String message, Throwable cause) { super(message, cause); }
}
