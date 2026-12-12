import ng.com.slide.*;
import ng.com.slide.desktop.*;

import javax.swing.*;
import java.awt.*;

/** Minimal Swing client: joins a room, shows chat in the console and your camera in a window. */
public class SwingDemo {
    public static void main(String[] args) throws Exception {
        String room = args.length > 0 ? args[0] : SlideClient.newRoomCode();

        DesktopMediaEngine engine = new DesktopMediaEngine();
        VideoPanel me = new VideoPanel(); me.setMirror(true);
        VideoPanel them = new VideoPanel();
        engine.setLocalCameraSink(me);

        SlideListener listener = SlideSwing.onEdt(new SlideListener() {
            @Override public void onParticipantJoined(Participant p) {
                System.out.println(p.getName() + " joined");
                engine.setRemoteVideoSink(p.getId(), VideoKind.CAMERA, them);
            }
            @Override public void onChat(ChatMessage m) { System.out.println(m.senderName + ": " + m.text); }
            @Override public void onMeetingEnded(MeetingEnd e) { System.out.println(e.message()); }
            @Override public void onError(String msg) { System.err.println(msg); }
        });

        SlideClient client = new SlideClient(SlideClient.DEFAULT_SERVER, engine, listener);
        JoinResult r = client.join(room, "Ada", null).get();
        for (Participant p : r.peers) engine.setRemoteVideoSink(p.getId(), VideoKind.CAMERA, them);
        System.out.println("Invite: " + client.inviteLink());
        client.setCameraEnabled(true);

        JFrame f = new JFrame("Slide: " + room);
        JPanel grid = new JPanel(new GridLayout(1, 2)); grid.add(me); grid.add(them);
        f.add(grid);
        JButton mute = new JButton("Mute");
        mute.addActionListener(e -> { client.setMuted(!client.isMuted()); mute.setText(client.isMuted() ? "Unmute" : "Mute"); });
        f.add(mute, BorderLayout.SOUTH);
        f.setSize(720, 340);
        f.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        f.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { client.leave(); f.dispose(); System.exit(0); }
        });
        f.setVisible(true);
    }
}
