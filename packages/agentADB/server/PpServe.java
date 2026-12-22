// PpServe: a resident screen-dump server for pp. It runs on the phone as the shell user (app_process) and holds one
// UiAutomation connection, so a dump takes about 100-300 ms instead of the 3 s of a new `uiautomator dump` process.
// It listens on 127.0.0.1:<port> on the phone, which every app can reach. So a request starts with the first word of the secret
// file (mode 600, for the shell user only) and the answer with the second: no other app reads the screen, and none can answer
// in place of the server. One request per connection: a line "<word 1> dump <display id or -1>".
// The answer is the line "<word 2>", then a uiautomator-style XML (<node> elements with text, content-desc, bounds and more), then the server closes.
// -1 dumps the windows of display 0. The server stops after <idle> seconds with no request, and frees UiAutomation.
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.util.SparseArray;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class PpServe {
    static UiAutomation ua;

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        int idle = Integer.parseInt(args[1]);
        String[] secret = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[2])), StandardCharsets.UTF_8).trim().split(" ");
        if (secret.length != 2 || secret[0].length() < 32) throw new IllegalArgumentException("bad secret file");
        // UiAutomationShellWrapper is in /system/framework/uiautomator.jar (the class that `uiautomator dump` uses).
        Class<?> c = Class.forName("com.android.uiautomator.core.UiAutomationShellWrapper");
        Object w = c.getConstructor().newInstance();
        c.getMethod("connect").invoke(w);
        ua = (UiAutomation) c.getMethod("getUiAutomation").invoke(w);
        AccessibilityServiceInfo info = ua.getServiceInfo();
        info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ua.setServiceInfo(info);
        ServerSocket ss = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
        ss.setSoTimeout(idle * 1000);
        System.out.println("ready " + port);
        while (true) {
            Socket s;
            try { s = ss.accept(); } catch (java.net.SocketTimeoutException e) { break; }
            try (Socket k = s) {
                k.setSoTimeout(5000);
                String line = new BufferedReader(new InputStreamReader(k.getInputStream(), StandardCharsets.UTF_8)).readLine();
                if (line == null || !line.startsWith(secret[0] + " ")) continue;
                line = line.substring(secret[0].length() + 1);
                String out;
                if (line.startsWith("dump")) {
                    String[] p = line.trim().split(" +");
                    int disp = p.length > 1 ? Integer.parseInt(p[1]) : -1;
                    out = dump(disp < 0 ? 0 : disp);
                } else if ("ping".equals(line)) out = "pong\n";
                else if ("quit".equals(line)) { k.getOutputStream().write("bye\n".getBytes()); break; }
                else out = "error: unknown request\n";
                OutputStream o = k.getOutputStream();
                o.write((secret[1] + "\n").getBytes(StandardCharsets.UTF_8));
                o.write(out.getBytes(StandardCharsets.UTF_8));
                o.flush();
            } catch (Throwable t) {
                System.err.println("request failed: " + t);
            }
        }
        c.getMethod("disconnect").invoke(w);
        System.exit(0);
    }

    static String dump(int disp) {
        // Let the screen settle a short time: a dump during an animation gives old positions. pp wait polls anyway.
        try { ua.waitForIdle(150, 1500); } catch (Exception ignored) { }
        // The node cache of a long-lived connection can keep old nodes (a list after a scroll, a page after Back).
        // Each dump reads the screen fresh, as a new `uiautomator dump` does.
        ua.clearCache();
        StringBuilder b = new StringBuilder("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?><hierarchy display=\"" + disp + "\">");
        SparseArray<List<AccessibilityWindowInfo>> all = ua.getWindowsOnAllDisplays();
        List<AccessibilityWindowInfo> wins = all.get(disp);
        if (wins != null) {
            // The list is in z-order, top first: write the bottom window first, as the screen draws it.
            for (int i = wins.size() - 1; i >= 0; i--) {
                AccessibilityNodeInfo root = wins.get(i).getRoot();
                if (root != null) node(b, root, 0);
            }
        }
        return b.append("</hierarchy>\n").toString();
    }

    static void node(StringBuilder b, AccessibilityNodeInfo n, int index) {
        if (!n.isVisibleToUser()) return;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        b.append("<node index=\"").append(index).append('"');
        a(b, "text", n.getText());
        a(b, "resource-id", n.getViewIdResourceName());
        a(b, "class", n.getClassName());
        a(b, "package", n.getPackageName());
        a(b, "content-desc", n.getContentDescription());
        b.append(" checkable=\"").append(n.isCheckable()).append("\" checked=\"").append(n.isChecked())
            .append("\" clickable=\"").append(n.isClickable()).append("\" enabled=\"").append(n.isEnabled())
            .append("\" focusable=\"").append(n.isFocusable()).append("\" focused=\"").append(n.isFocused())
            .append("\" scrollable=\"").append(n.isScrollable()).append("\" long-clickable=\"").append(n.isLongClickable())
            .append("\" password=\"").append(n.isPassword()).append("\" selected=\"").append(n.isSelected())
            .append("\" bounds=\"[").append(r.left).append(',').append(r.top).append("][").append(r.right).append(',').append(r.bottom).append("]\">");
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo ch = n.getChild(i);
            if (ch != null) node(b, ch, i);
        }
        b.append("</node>");
    }

    static void a(StringBuilder b, String k, CharSequence v) {
        b.append(' ').append(k).append("=\"");
        if (v != null) {
            for (int i = 0; i < v.length(); i++) {
                char ch = v.charAt(i);
                switch (ch) {
                    case '&': b.append("&amp;"); break;
                    case '<': b.append("&lt;"); break;
                    case '>': b.append("&gt;"); break;
                    case '"': b.append("&quot;"); break;
                    case '\n': b.append("&#10;"); break;
                    default: if (ch >= 0x20 || ch == '\t') b.append(ch);
                }
            }
        }
        b.append('"');
    }
}
