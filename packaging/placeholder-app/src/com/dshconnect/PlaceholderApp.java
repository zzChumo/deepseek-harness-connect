package com.dshconnect;

import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

/**
 * Placeholder desktop app used only to validate the Windows packaging pipeline.
 *
 * <p>It is intentionally tiny and dependency-free (Swing only), and is compiled
 * by build-installer.sh with the Linux JDK 17 (--release 17) so the resulting
 * jar runs on the bundled Windows JRE 17. The real app-image will replace this
 * jar and the placeholder launcher later.</p>
 */
public final class PlaceholderApp {

    private PlaceholderApp() {
    }

    public static void main(String[] args) {
        boolean smokeTest = false;
        for (String arg : args) {
            if ("--smoke-test".equals(arg)) {
                smokeTest = true;
            }
        }

        String message = "DSH Connect packaging placeholder is running.\n"
                + "java.version  = " + System.getProperty("java.version") + "\n"
                + "java.home     = " + System.getProperty("java.home") + "\n"
                + "os.name       = " + System.getProperty("os.name") + "\n"
                + "file.encoding = " + System.getProperty("file.encoding");

        if (smokeTest) {
            System.out.println(message);
            return;
        }

        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("DSH Connect");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.add(new JLabel("<html><pre>" + message + "</pre></html>"));
            frame.setSize(560, 220);
            frame.setLocationRelativeTo(null);
            frame.setVisible(true);
        });
    }
}
