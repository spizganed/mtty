// PpServe: the phone side of the Go pp. One resident process of the shell user (app_process) that reads the screen through
// UiAutomation and sends the input. One pp step is one request: the server checks the app, acts and answers with the change.
//
// SAFETY: allowed(), needFront() and send(). Each input names the package and the display. In the same request, right before
// the input, the server checks that the package is on top of that display and owns the window at that point. On Android 13 and
// newer the input also carries the uid of that window: the system drops it when another app is there at that very moment.
//
// It listens on an abstract Unix socket (SELinux lets the shell user make no socket file in /data/local/tmp). Only root and
// the shell user get an answer (peer uid). The name of the socket is random and is in a file that only the shell user reads,
// so no other app can take the name first and answer in place of the server. No TCP port, no secret in a command line.
// A request is one line of JSON, the answer is one JSON object, then the server closes. Each connection has its own thread.
// UiAutomation has one owner on a phone: the server lets it go after RELEASE ms with no request, so other tools can use it.
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.ClipData;
import android.graphics.Rect;
import android.graphics.Region;
import android.net.Credentials;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Build;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class PpServe {
    static final String TMP = "/data/local/tmp/";
    static final int RELEASE = 3000;
    static final int SDK = Build.VERSION.SDK_INT;
    static String version;

    /** Ends a request: the exit code of pp and its message. */
    static class Stop extends Exception {
        final int code;
        Stop(int code, String message) { super(message); this.code = code; }
    }

    // ---- the process and its socket

    public static void main(String[] args) throws Exception {
        version = args[0];
        Looper.prepareMainLooper();
        int idle = Integer.parseInt(args[1]) * 1000;
        // One server for the phone. A server of another version gets "quit" before: wait until it has ended.
        FileLock lock = null;
        RandomAccessFile lockFile = new RandomAccessFile(TMP + "ppserve.lock", "rw");
        for (int i = 0; i < 100 && lock == null; i++) {
            lock = lockFile.getChannel().tryLock();
            if (lock == null) Thread.sleep(100);
        }
        if (lock == null) { System.out.println("another server runs"); return; }
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        StringBuilder name = new StringBuilder("ppserve-");
        for (byte b : random) name.append(String.format("%02x", b));
        LocalServerSocket ss = new LocalServerSocket(name.toString());
        File file = new File(TMP + "ppserve.name"); // the umask of the start command keeps it for the shell user
        Files.write(file.toPath(), (name + "\n").getBytes(StandardCharsets.UTF_8));
        used = now();
        Thread watch = new Thread(() -> {
            while (true) {
                SystemClock.sleep(500);
                synchronized (uaLock) {
                    if (active > 0) continue;
                    if (ua != null && now() - used > RELEASE) release();
                    if (!quit && now() - used < idle) continue;
                    release();
                }
                file.delete();
                android.os.Process.killProcess(android.os.Process.myPid()); // halt(0) hung once, with the lock held
            }
        });
        watch.start();
        new Thread(() -> {
            while (true) {
                try { LocalSocket s = ss.accept(); new Thread(() -> serve(s)).start(); }
                catch (IOException e) { System.err.println("accept: " + e); quit = true; return; }
            }
        }).start();
        Looper.loop(); // the client part of the accessibility service posts to the main looper
    }

    static volatile boolean quit;
    static int active; // requests in work, under uaLock
    static long used;

    static long now() { return SystemClock.uptimeMillis(); }

    static void serve(LocalSocket s) {
        try (LocalSocket k = s) {
            Credentials peer = k.getPeerCredentials();
            if (peer.getUid() != 0 && peer.getUid() != 2000) return;
            k.setSoTimeout(5000);
            String line = new BufferedReader(new InputStreamReader(k.getInputStream(), StandardCharsets.UTF_8)).readLine();
            if (line == null) return;
            JSONObject out = new JSONObject();
            synchronized (uaLock) { active++; }
            try {
                JSONObject q = new JSONObject(line);
                if (q.optString("op").equals("quit")) quit = true;
                else if (quit || !version.equals(q.optString("v"))) out.put("version", version);
                else new Step(q, out).run();
            } catch (Stop e) {
                out.put("code", e.code).put("err", e.getMessage());
            } catch (Throwable e) {
                Throwable t = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
                // The name and the place only: a message can hold text of the screen.
                StackTraceElement[] at = t.getStackTrace();
                out.put("code", 1).put("err", "pp: the phone server failed: " + t.getClass().getSimpleName() + (at.length > 0 ? " at " + at[0] : ""));
                System.err.println(t.getClass() + " " + java.util.Arrays.toString(at));
            } finally {
                synchronized (uaLock) { active--; used = now(); }
            }
            k.getOutputStream().write(out.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            System.err.println("connection: " + e.getClass());
        }
    }

    // ---- system services

    static Object service(String name, String type) throws Exception {
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, name);
        return b == null ? null : Class.forName(type + "$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
    }

    static Object call(Object o, String method, int arg) throws Exception { return o.getClass().getMethod(method, int.class).invoke(o, arg); }

    static String exec(List<String> cmd) throws Exception {
        ProcessBuilder p = new ProcessBuilder(cmd).redirectErrorStream(true);
        p.environment().remove("CLASSPATH"); // am is a program of its own on older Android
        Process r = p.start();
        r.getOutputStream().close();
        String out = read(r.getInputStream());
        r.waitFor();
        return out.trim();
    }

    static String read(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] part = new byte[16384];
        for (int n; (n = in.read(part)) > 0; ) b.write(part, 0, n);
        return b.toString("UTF-8");
    }

    static String lastLine(String s) { return s.substring(s.lastIndexOf('\n') + 1).trim(); }

    /** The package of the top activity of a display, "" for none. */
    static String top(int display) throws Exception {
        IBinder am = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "activity");
        ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
        am.dumpAsync(p[1].getFileDescriptor(), new String[] {"activities"});
        p[1].close();
        return Match.top(read(new ParcelFileDescriptor.AutoCloseInputStream(p[0])), display);
    }

    static boolean locked() throws Exception {
        Object wm = service("window", "android.view.IWindowManager");
        return (boolean) wm.getClass().getMethod("isKeyguardLocked").invoke(wm);
    }

    static final Map<String, Integer> UIDS = new ConcurrentHashMap<>();

    static int uid(String pkg) throws Exception {
        Integer known = UIDS.get(pkg);
        if (known != null) return known;
        Object pm = service("package", "android.content.pm.IPackageManager");
        // Android 13 made the flags a long.
        int u = (int) (SDK >= 33
                ? pm.getClass().getMethod("getPackageUid", String.class, long.class, int.class).invoke(pm, pkg, 0L, 0)
                : pm.getClass().getMethod("getPackageUid", String.class, int.class, int.class).invoke(pm, pkg, 0, 0));
        UIDS.put(pkg, u);
        return u;
    }

    // ---- UiAutomation

    static final Object uaLock = new Object();
    static UiAutomation ua;
    static HandlerThread looper;
    static final Map<String, Long> EVENTS = new ConcurrentHashMap<>(); // the last change of each app
    static final Object eventLock = new Object();

    static UiAutomation ui() throws Exception {
        synchronized (uaLock) {
            if (ua != null) return ua;
            looper = new HandlerThread("ui");
            looper.start();
            Object link = Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
            for (int i = 0; ; i++) {
                UiAutomation u = (UiAutomation) UiAutomation.class.getConstructor(Looper.class, Class.forName("android.app.IUiAutomationConnection"))
                    .newInstance(looper.getLooper(), link);
                try {
                    // The accessibility services of the person (TalkBack) go on.
                    UiAutomation.class.getMethod("connect", int.class).invoke(u, UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
                    ua = u;
                    break;
                } catch (InvocationTargetException e) {
                    // One owner at a time. The server of a pp before mtty 3.7.0 keeps it for 10 min: end that one.
                    if (i == 0) exec(java.util.Arrays.asList("pkill", "-f", "[P]pServe .*ppserve[.]secret"));
                    if (i == 30) { looper.quit(); throw new Stop(1, "pp: another program reads the screen of the phone (uiautomator, Appium). End it and try again."); }
                    SystemClock.sleep(100);
                }
            }
            AccessibilityServiceInfo info = ua.getServiceInfo();
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ua.setServiceInfo(info);
            ua.setOnAccessibilityEventListener(e -> {
                if (e.getPackageName() == null) return;
                EVENTS.put(e.getPackageName().toString(), now());
                synchronized (eventLock) { eventLock.notifyAll(); }
            });
            return ua;
        }
    }

    static void release() {
        if (ua == null) return;
        try { UiAutomation.class.getMethod("disconnect").invoke(ua); } catch (Exception e) { System.err.println("disconnect: " + e.getClass()); }
        looper.quit();
        ua = null;
    }

    /** The node cache of a long connection keeps old nodes (a list after a scroll). Each read is fresh. */
    static void clearCache(UiAutomation u) throws Exception {
        if (SDK >= 34) { u.clearCache(); return; }
        Class<?> c = Class.forName("android.view.accessibility.AccessibilityInteractionClient");
        Object client = c.getMethod("getInstance").invoke(null);
        for (Method m : c.getMethods()) {
            if (!m.getName().equals("clearCache")) continue;
            if (m.getParameterTypes().length == 0) m.invoke(client);
            else m.invoke(client, UiAutomation.class.getMethod("getConnectionId").invoke(u));
        }
    }

    // ---- the screen

    static class Node {
        String text, desc, label, cls, id, pkg;
        Rect bounds, seen; // seen: the part inside its window, null for none
        boolean control;
    }

    static class Window {
        String pkg = "";
        Region area = new Region();
        AccessibilityNodeInfo root;
    }

    static class Screen {
        final List<Window> windows = new ArrayList<>(); // the top one first
        final List<Node> nodes = new ArrayList<>();     // in the order of drawing, only of the app
        AccessibilityNodeInfo field; // the field with the focus, null when there is none that can be read (a terminal)
        final StringBuilder xml = new StringBuilder("<hierarchy>");

        List<String> labels() {
            List<String> l = new ArrayList<>();
            for (Node n : nodes) { String t = n.text.isEmpty() ? n.desc : n.text; if (!t.isEmpty()) l.add(t); }
            return l;
        }

        String sign() {
            StringBuilder b = new StringBuilder();
            for (Node n : nodes) b.append(n.text).append('\1').append(n.desc).append('\1').append(n.bounds.toShortString()).append('\2');
            return b.toString();
        }
    }

    static String str(CharSequence s) { return s == null ? "" : s.toString(); }

    /** Adds the node and what is below it. Returns the label that a parent without one gets from it (a control keeps its own). */
    static String node(Screen s, Window w, AccessibilityNodeInfo n, int index, boolean mine) {
        if (!n.isVisibleToUser()) return "";
        Node o = new Node();
        o.text = str(n.getText()); o.desc = str(n.getContentDescription()); o.cls = str(n.getClassName());
        o.id = str(n.getViewIdResourceName()); o.pkg = str(n.getPackageName());
        o.bounds = new Rect();
        n.getBoundsInScreen(o.bounds);
        Rect seen = new Rect(o.bounds);
        if (seen.intersect(w.area.getBounds())) o.seen = seen;
        o.control = n.isClickable() || n.isLongClickable() || n.isEditable();
        if (mine) s.nodes.add(o);
        if (mine && n.isFocused() && n.isEditable()) s.field = n;
        StringBuilder b = s.xml;
        b.append("<node index=\"").append(index).append('"');
        attr(b, "text", o.text); attr(b, "resource-id", o.id); attr(b, "class", o.cls); attr(b, "package", o.pkg); attr(b, "content-desc", o.desc);
        b.append(" clickable=\"").append(n.isClickable()).append("\" long-clickable=\"").append(n.isLongClickable())
            .append("\" editable=\"").append(n.isEditable()).append("\" checkable=\"").append(n.isCheckable())
            .append("\" checked=\"").append(n.isChecked()).append("\" selected=\"").append(n.isSelected())
            .append("\" enabled=\"").append(n.isEnabled()).append("\" focused=\"").append(n.isFocused())
            .append("\" scrollable=\"").append(n.isScrollable()).append("\" bounds=\"[").append(o.bounds.left).append(',').append(o.bounds.top)
            .append("][").append(o.bounds.right).append(',').append(o.bounds.bottom).append("]\">");
        o.label = o.text.isEmpty() ? o.desc : o.text;
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo ch = n.getChild(i);
            if (ch == null) continue;
            String l = node(s, w, ch, i, mine);
            if (o.label.isEmpty()) o.label = l;
        }
        b.append("</node>");
        return n.isClickable() ? "" : o.label;
    }

    static void attr(StringBuilder b, String k, String v) {
        b.append(' ').append(k).append("=\"");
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
        b.append('"');
    }

    // ---- input

    static void setDisplay(InputEvent e, int display) throws Exception {
        if (SDK >= 29) InputEvent.class.getMethod("setDisplayId", int.class).invoke(e, display);
    }

    /** Sends one event to the windows of this uid only. */
    static void inject(InputEvent e, int display, int uid, boolean wait) throws Exception {
        setDisplay(e, display);
        boolean ok = false;
        if (SDK >= 33) {
            Class<?> c = Class.forName(SDK >= 34 ? "android.hardware.input.InputManagerGlobal" : "android.hardware.input.InputManager");
            Object im = c.getMethod("getInstance").invoke(null);
            try {
                ok = (boolean) c.getMethod("injectInputEvent", InputEvent.class, int.class, int.class).invoke(im, e, wait ? 2 : 0, uid);
            } catch (InvocationTargetException x) {
                if (!(x.getCause() instanceof IllegalArgumentException)) throw x;
                throw new Stop(10, "pp: another app is at that place now: no input");
            }
        } else ok = ui().injectInputEvent(e, wait);
        if (!ok) throw new Stop(1, "pp: the app did not take the input in time");
    }

    static void motion(int display, int uid, long down, int action, float x, float y) throws Exception {
        MotionEvent.PointerProperties p = new MotionEvent.PointerProperties();
        p.id = 0; p.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords c = new MotionEvent.PointerCoords();
        c.x = x; c.y = y; c.pressure = action == MotionEvent.ACTION_UP ? 0 : 1; c.size = 1;
        MotionEvent e = MotionEvent.obtain(down, now(), action, 1, new MotionEvent.PointerProperties[] {p}, new MotionEvent.PointerCoords[] {c},
            0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try { inject(e, display, uid, action != MotionEvent.ACTION_MOVE); } finally { e.recycle(); }
    }

    static void touch(int display, int uid, int x1, int y1, int x2, int y2, int ms) throws Exception {
        long down = now();
        boolean done = false;
        try {
            motion(display, uid, down, MotionEvent.ACTION_DOWN, x1, y1);
            for (long t; (t = now() - down) < ms; SystemClock.sleep(8)) {
                float part = (float) t / ms;
                if (x1 != x2 || y1 != y2) motion(display, uid, down, MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * part, y1 + (y2 - y1) * part);
            }
            if (x1 != x2 || y1 != y2) motion(display, uid, down, MotionEvent.ACTION_MOVE, x2, y2);
            motion(display, uid, down, MotionEvent.ACTION_UP, x2, y2);
            done = true;
        } finally {
            if (!done) try { motion(display, uid, down, MotionEvent.ACTION_CANCEL, x2, y2); } catch (Exception ignored) { }
        }
    }

    static void press(int display, int uid, int code) throws Exception {
        long t = now();
        for (int action = 0; action < 2; action++)
            inject(new KeyEvent(t, now(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), display, uid, true);
    }

    /** Wakes the power group of the display. The system takes this key itself, no app sees it. */
    static void wake(int display) throws Exception {
        String d = "" + display;
        exec(display == 0 ? java.util.Arrays.asList("input", "keyevent", "224") : java.util.Arrays.asList("input", "-d", d, "keyevent", "224"));
    }

    // ---- the clipboard of the phone

    static class Clip {
        final Object service = service("clipboard", "android.content.IClipboard");

        Clip() throws Exception { }

        /** The arguments differ on each Android version: the clip, the package, a tag, then the user and the device (both 0). */
        Object invoke(String name, ClipData clip) throws Exception {
            for (Method m : service.getClass().getMethods()) {
                if (!m.getName().equals(name)) continue;
                Class<?>[] t = m.getParameterTypes();
                Object[] a = new Object[t.length];
                int strings = 0;
                for (int i = 0; i < t.length; i++) {
                    if (t[i] == ClipData.class) a[i] = clip;
                    else if (t[i] == String.class) a[i] = strings++ == 0 ? "com.android.shell" : null;
                    else if (t[i] == int.class) a[i] = 0;
                }
                return m.invoke(service, a);
            }
            throw new NoSuchMethodException(name);
        }

        ClipData get() throws Exception { return (ClipData) invoke("getPrimaryClip", null); }

        void set(ClipData c) throws Exception {
            // No "copied" preview on the screen of the person.
            PersistableBundle x = c.getDescription().getExtras() == null ? new PersistableBundle() : new PersistableBundle(c.getDescription().getExtras());
            x.putBoolean("com.android.systemui.SUPPRESS_CLIPBOARD_OVERLAY", true);
            c.getDescription().setExtras(x);
            invoke("setPrimaryClip", c);
        }
    }

    // ---- one request

    /** The last input on a display: a step that comes soon after it waits until the screen settles. */
    static class Last { long at; String before = ""; }
    static final Map<Integer, Last> LAST = new ConcurrentHashMap<>();
    static final Object typeLock = new Object();
    static String home; // the app that answers the HOME intent

    static class Step {
        final JSONObject q, out;
        final String op, pkg, label;
        final int display, n;
        final boolean homeToo, change;
        final Set<String> overlays = new HashSet<>();
        final JSONArray notes = new JSONArray();
        int w, h, dpi;
        long touched;
        List<String> before = new ArrayList<>();

        Step(JSONObject q, JSONObject out) throws Exception {
            this.q = q; this.out = out;
            op = q.getString("op"); pkg = q.optString("pkg"); label = q.optString("label");
            display = q.getInt("display"); n = q.optInt("n", 1);
            homeToo = q.optBoolean("home") && display == 0;
            change = q.optBoolean("change");
            JSONArray o = q.optJSONArray("overlays");
            for (int i = 0; o != null && i < o.length(); i++) overlays.add(o.getString(i));
            out.put("code", 0).put("notes", notes);
        }

        void run() throws Exception {
            if (op.equals("ping")) return;
            if (op.equals("locked")) { out.put("code", locked() ? 0 : 1); return; }
            display();
            if (op.equals("display")) return;
            if (pkg.isEmpty()) throw new Stop(1, "pp: no app is set");
            if (homeToo && home == null)
                home = lastLine(exec(java.util.Arrays.asList("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"))).split("/")[0];
            switch (op) {
                case "front":
                    if (q.optBoolean("need")) { needFront(); if (q.optBoolean("wake") && display == 0) { wake(0); SystemClock.sleep(600); } }
                    else out.put("code", front(top(display)) ? 0 : 1);
                    return;
                case "open": open(); return;
                case "dump": dump(); return;
                case "wait": await(); return;
                case "find": find(); return;
                case "xy": { Node o = locate(); out.put("box", box(o.seen)); return; }
                default: input();
            }
        }

        // -- checks

        void display() throws Exception {
            Object info = call(service("display", "android.hardware.display.IDisplayManager"), "getDisplayInfo", display);
            if (info == null) throw new Stop(12, "pp: the second display of this session is gone. Run pp display hidden again (or pp display off for the phone screen).");
            Class<?> c = info.getClass();
            w = c.getField("logicalWidth").getInt(info); h = c.getField("logicalHeight").getInt(info); dpi = c.getField("logicalDensityDpi").getInt(info);
            out.put("w", w).put("h", h).put("dpi", dpi);
            if (display == 0 || op.equals("display")) return;
            touch();
            boolean asleep = new File(TMP + "pp-asleep-" + display).delete();
            if (!asleep && c.getField("state").getInt(info) != 1) return;
            wake(display);
            SystemClock.sleep(1000);
        }

        /** The idle watchdog of the display counts from the last use. */
        void touch() throws Exception {
            if (display == 0 || touched > 0 && now() - touched < 10000) return;
            touched = now();
            Files.write(new File(TMP + "pp-last-" + display).toPath(), (System.currentTimeMillis() / 1000 + "\n").getBytes());
        }

        boolean front(String top) { return top.equals(pkg) || homeToo && top.equals(home); }

        /** Apps that may get input: the app under test. With PP_HOME=1 also the home app and the shade over it. */
        boolean allowed(String p) { return p.equals(pkg) || homeToo && (p.equals(home) || p.equals("com.android.systemui")); }

        void needFront() throws Exception {
            long end = now() + 1000;
            for (int backs = 0; ; ) {
                String top = top(display);
                if (front(top)) return;
                if (display > 0 && overlays.contains(top) && backs++ < 3) { closeOverlay(top); continue; }
                if (display == 0 && locked()) throw new Stop(11, "pp: the phone is locked. Run pp display hidden: it works while the phone is locked.");
                // Between two activities no one is on top for a moment.
                if (top.isEmpty() && now() < end) { SystemClock.sleep(50); continue; }
                boolean say = !top.isEmpty() && (display > 0 || top.endsWith("permissioncontroller") || top.endsWith("packageinstaller"));
                throw new Stop(10, "pp: " + pkg + " is not in front" + (say ? ", " + top + " is. pp acts only in " + pkg + "." : ".")
                    + (display > 0 ? " Run pp open." : " The person uses the phone: run pp display hidden --open."));
            }
        }

        void closeOverlay(String top) throws Exception {
            press(display, uid(top), KeyEvent.KEYCODE_BACK);
            notes.put("pp: closed the overlay of " + top + " on display " + display);
            SystemClock.sleep(1000);
        }

        /** The uid that gets a touch at this point. Another app over it (a bubble, a dialog, the keyboard): no input. */
        int owner(Screen s, int x, int y) throws Exception {
            for (Window win : s.windows) {
                if (!win.area.contains(x, y)) continue;
                if (!allowed(win.pkg)) throw new Stop(10, "pp: " + (win.pkg.isEmpty() ? "another window" : win.pkg) + " lies over " + pkg + " at " + x + "," + y + ": no input");
                return uid(win.pkg);
            }
            throw new Stop(10, "pp: no window of " + pkg + " at " + x + "," + y + ": no input");
        }

        /** Every touch goes through here: the app is on top of the display, and it owns the window at the point. */
        void send(Screen s, int x1, int y1, int x2, int y2, int ms) throws Exception {
            mark(s);
            needFront();
            PpServe.touch(display, owner(s, x1, y1), x1, y1, x2, y2, ms);
            LAST.get(display).at = now();
        }

        void sendKey(Screen s, int code) throws Exception {
            mark(s);
            needFront();
            press(display, uid(keyPkg()), code);
            LAST.get(display).at = now();
        }

        /** The app that has the focus: a key goes there. Never one that is not allowed. */
        String keyPkg() throws Exception { return homeToo ? top(display) : pkg; }

        void mark(Screen s) {
            Last l = new Last();
            l.at = now(); l.before = s.sign();
            LAST.put(display, l);
            before = s.labels();
        }

        // -- reading

        Screen screen(boolean all) throws Exception {
            UiAutomation u = ui();
            clearCache(u);
            List<AccessibilityWindowInfo> wins = SDK >= 30 ? u.getWindowsOnAllDisplays().get(display) : display == 0 ? u.getWindows() : null;
            Screen s = new Screen();
            if (wins != null) for (AccessibilityWindowInfo i : wins) {
                Window win = new Window();
                if (SDK >= 30) i.getRegionInScreen(win.area);
                else { Rect r = new Rect(); i.getBoundsInScreen(r); win.area.set(r); }
                win.root = i.getRoot();
                if (win.root != null) win.pkg = str(win.root.getPackageName());
                s.windows.add(win);
            }
            for (int i = s.windows.size() - 1; i >= 0; i--) {
                Window win = s.windows.get(i);
                if (win.root != null && (all || allowed(win.pkg))) node(s, win, win.root, 0, allowed(win.pkg));
            }
            s.xml.append("</hierarchy>");
            return s;
        }

        void pause(long ms) throws Exception {
            touch();
            long from = now(), end = from + ms;
            // No more reads than one each 50 ms, also when the app sends events all the time.
            SystemClock.sleep(Math.min(ms, 50));
            synchronized (eventLock) {
                for (long t; (t = now()) < end && EVENTS.getOrDefault(pkg, 0L) < from; ) eventLock.wait(end - t);
            }
        }

        /** Reads until texts and places stay the same for 100 ms, 1 s at most. With no change yet, it gives the app 400 ms to start one. */
        Screen settle() throws Exception {
            still = false;
            // A read during an animation takes up to a second: each node waits for a frame of the app. So first let the
            // events of the app stop for 120 ms. An app that sends them all the time (a spinner) gets 500 ms.
            Last l = LAST.get(display);
            if (l != null)
                for (long t; (t = now()) - l.at < 500 && (t - l.at < 150 || t - EVENTS.getOrDefault(pkg, 0L) < 120); ) SystemClock.sleep(20);
            Screen s = screen(false);
            // Nothing at all: a new link to the accessibility service, or an app that just starts. Give it 1 s.
            for (long end = now() + 1000; s.nodes.isEmpty() && now() < end; s = screen(false)) SystemClock.sleep(50);
            if (l == null || now() - l.at > 1000) return s;
            String sign = s.sign();
            for (long same = now(); now() - l.at < 1000 && (now() - same < 100 || sign.equals(l.before) && now() - l.at < 400 || s.nodes.isEmpty()); ) {
                SystemClock.sleep(40);
                s = screen(false);
                String next = s.sign();
                if (!next.equals(sign)) { sign = next; same = now(); }
                still = now() - same >= 100;
            }
            return s;
        }

        JSONArray box(Rect r) { return new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom); }

        void changed() throws Exception {
            if (!change) return;
            Screen s = settle();
            out.put("before", new JSONArray(before)).put("after", new JSONArray(s.labels()));
            String top = s.nodes.isEmpty() ? top(display) : pkg;
            if (!front(top)) notes.put("pp: " + (top.isEmpty() || display == 0 ? "another app" : top) + " is on top now, not " + pkg);
        }

        void dump() throws Exception {
            if (q.optBoolean("need")) needFront();
            boolean all = q.optBoolean("all");
            Screen s = settle();
            if (all) s = screen(true);
            if (s.nodes.isEmpty()) notes.put("pp: " + (display > 0 ? "display " + display : "the phone screen") + " shows nothing of " + pkg + ". Run " + (display > 0 ? "pp open." : "pp display hidden --open."));
            out.put("xml", s.xml);
        }

        /** The failure of a label: the screen, and the other app that shows it. */
        Stop missing(int code, String message) throws Exception {
            out.put("xml", screen(false).xml);
            for (Window win : screen(true).windows) {
                if (win.root == null || allowed(win.pkg)) continue;
                Screen other = new Screen();
                node(other, win, win.root, 0, true);
                for (Node o : other.nodes)
                    if (!label.isEmpty() && (Match.fold(o.text).equals(Match.fold(label)) || Match.fold(o.desc).equals(Match.fold(label))))
                        return new Stop(code, message + "\npp: " + win.pkg + " shows it, over " + pkg + ". pp acts only in " + pkg + ": tell the user.");
            }
            return new Stop(code, message);
        }

        boolean still; // settle() saw the same screen for 100 ms
        Screen seen;   // the screen that locate() read last

        /** The node of the label, when it stands still: the same place in two reads. */
        Node locate() throws Exception {
            needFront();
            JSONObject at = q.optJSONObject("at");
            seen = settle();
            if (at != null) {
                for (Node o : seen.nodes)
                    if (o.control && o.seen != null && o.label.equals(at.getString("label")) && o.cls.equals(at.getString("class")) && o.id.equals(at.getString("id"))
                        && box(o.bounds).toString().equals(at.getJSONArray("box").toString())) return o;
                throw new Stop(2, "pp: " + q.optString("ref") + " is not there any more. Run pp ui again.");
            }
            long from = now(), end = from + q.optInt("wait", 5000);
            Rect last = null;
            while (true) {
                List<Node> mine = new ArrayList<>();
                List<String[]> names = new ArrayList<>();
                for (Node o : seen.nodes) if (o.seen != null) { mine.add(o); names.add(new String[] {o.text, o.desc}); }
                Match m = new Match(names, label, now() - from >= 2000);
                Node hit = n >= 1 && m.hits.size() >= n ? mine.get(m.hits.get(n - 1)) : null;
                if (hit != null && (still || hit.seen.equals(last))) { if (!m.note.isEmpty()) notes.put(m.note); return hit; }
                still = false;
                last = hit == null ? null : hit.seen;
                if (now() >= end) break;
                if (hit != null) SystemClock.sleep(80); else pause(300);
                seen = screen(false);
            }
            needFront();
            throw missing(2, "pp: no node: " + label + (n > 1 ? " (number " + n + ")" : ""));
        }

        boolean has(Screen s) {
            for (Node o : s.nodes) if (o.text.contains(label) || o.desc.contains(label)) return true;
            return false;
        }

        void await() throws Exception {
            boolean gone = q.optBoolean("gone");
            long end = now() + q.optLong("wait");
            // expect reads once: after an input it lets the screen settle first.
            Screen s = settle();
            while (true) {
                // A screen with nothing of the app says nothing about the text.
                if (!s.nodes.isEmpty() && has(s) != gone) return;
                if (now() >= end) break;
                pause(Math.min(300, Math.max(1, end - now())));
                display();
                s = screen(false);
            }
            throw missing(3, "pp: timed out waiting for: " + label + (gone ? " (to go away)" : ""));
        }

        // -- acting

        void open() throws Exception {
            before = front(top(display)) && !q.optBoolean("restart") ? screen(false).labels() : before;
            if (q.optBoolean("restart")) exec(java.util.Arrays.asList("am", "force-stop", pkg));
            String act = lastLine(exec(java.util.Arrays.asList("cmd", "package", "resolve-activity", "--brief", "-c", "android.intent.category.LAUNCHER", pkg)));
            if (!act.startsWith(pkg + "/")) throw new Stop(1, "pp: no app to open: " + pkg + ". Check the id: adb shell pm list packages");
            List<String> cmd = new ArrayList<>(java.util.Arrays.asList("am", "start", "--display", "" + display, "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-n", act));
            JSONArray more = q.optJSONArray("args");
            for (int i = 0; more != null && i < more.length(); i++) cmd.add(more.getString(i));
            String said = exec(cmd);
            Last l = new Last();
            l.at = now();
            LAST.put(display, l);
            int backs = 0;
            // An app that starts slowly is on top soon. Another app that stays on top 5 s is a dialog or a picker over it.
            for (long start = now(), end = start + 20000; now() < end; ) {
                String top = top(display);
                if (!top.isEmpty() && !front(top)) end = Math.min(end, start + 5000);
                if (front(top)) {
                    if (!screen(false).nodes.isEmpty()) { l.at = now(); changed(); return; }
                } else if (display > 0 && overlays.contains(top) && backs++ < 3) closeOverlay(top);
                pause(200);
            }
            try { needFront(); } catch (Stop e) { throw new Stop(e.code, e.getMessage().replace(" Run pp open.", " Run pp open --restart to end it and start again.") + (said.contains("Error") ? "\n" + said : "")); }
            throw new Stop(3, "pp: " + pkg + " is in front, but shows nothing to read");
        }

        void find() throws Exception {
            needFront();
            Screen s = settle();
            List<String> first = s.labels();
            for (int i = 0; !has(s); i++) {
                if (i >= q.optInt("n", 8)) throw missing(2, "pp: no node after scrolling: " + label);
                send(s, w / 2, h * 70 / 100, w / 2, h * 30 / 100, 300);
                s = settle();
            }
            before = first;
            changed();
        }

        void input() throws Exception {
            JSONArray a = q.optJSONArray("args");
            switch (op) {
                case "tap": case "hold": {
                    Node o = locate();
                    int x = o.seen.centerX(), y = o.seen.centerY();
                    send(seen, x, y, x, y, op.equals("hold") ? 800 : 0);
                    break;
                }
                case "swipe": {
                    needFront();
                    int times = q.optInt("n", 1);
                    for (int i = 0; i < times; i++) {
                        Screen s = i == 0 ? settle() : screen(false);
                        List<String> first = before;
                        send(s, a.getInt(0), a.getInt(1), a.getInt(2), a.getInt(3), a.getInt(4));
                        if (i > 0) before = first;
                    }
                    break;
                }
                case "scroll": {
                    needFront();
                    int from = h * q.getInt("from") / 100, to = h * q.getInt("to") / 100, times = q.optInt("n", 1);
                    for (int i = 0; i < times; i++) {
                        Screen s = i == 0 ? settle() : screen(false);
                        List<String> first = before;
                        send(s, w / 2, from, w / 2, to, q.getInt("ms"));
                        if (i > 0) before = first;
                    }
                    break;
                }
                case "key": key(); break;
                case "type": type(); break;
                default: throw new Stop(1, "pp: unknown request: " + op);
            }
            changed();
        }

        void key() throws Exception {
            String name = q.getString("key");
            int code = KeyEvent.keyCodeFromString(name);
            if (code == KeyEvent.KEYCODE_UNKNOWN) throw new Stop(1, "pp: no key: " + name + " (enter, back, del, paste, or an Android key name or number)");
            // These act on the phone of the person, not on the app of the second display.
            if (display > 0 && (code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_POWER || code == KeyEvent.KEYCODE_SLEEP || code == KeyEvent.KEYCODE_APP_SWITCH))
                throw new Stop(1, "pp: key " + name + " acts on the whole phone: not on a second display");
            needFront();
            sendKey(settle(), code);
        }

        String text(AccessibilityNodeInfo f) { return f == null || f.isShowingHintText() ? "" : str(f.getText()); }

        /**
         * Android lets no app on a second display read the clipboard: there the text goes into the field directly.
         * On the phone screen it goes through the clipboard first, as a person pastes it.
         */
        void type() throws Exception {
            String text = q.getString("text");
            needFront();
            Screen s = settle();
            if (display > 0 && insert(s, text)) return;
            String why = display > 0 ? "no field that takes the text" : paste(s, text);
            if (why == null) return;
            if (display == 0 && insert(screen(false), text)) return;
            notes.put("pp: " + why + ": typing through the keyboard");
            KeyEvent[] events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray());
            if (events == null) throw new Stop(1, "pp: the keyboard has no key for a character of this text");
            mark(s);
            needFront();
            int uid = uid(keyPkg());
            for (KeyEvent e : events) inject(new KeyEvent(now(), now(), e.getAction(), e.getKeyCode(), 0, e.getMetaState(), KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), display, uid, true);
            LAST.get(display).at = now();
        }

        /** Puts the text at the cursor of the field with the focus. False when the field does not take it. */
        boolean insert(Screen s, String text) throws Exception {
            AccessibilityNodeInfo f = s.field;
            String was = text(f);
            if (f == null || f.isPassword() && !was.isEmpty()) return false; // a password reads as dots
            int a = f.getTextSelectionStart(), b = f.getTextSelectionEnd();
            if (a < 0 || b < 0 || Math.max(a, b) > was.length()) a = b = was.length();
            mark(s);
            needFront();
            Bundle set = new Bundle();
            set.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, was.substring(0, Math.min(a, b)) + text + was.substring(Math.max(a, b)));
            if (!f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, set)) return false;
            LAST.get(display).at = now();
            Bundle cursor = new Bundle();
            cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, Math.min(a, b) + text.length());
            cursor.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, Math.min(a, b) + text.length());
            for (long end = now() + 1000; now() < end; SystemClock.sleep(30)) {
                AccessibilityNodeInfo is = screen(false).field;
                if (is == null || !is.isPassword() && !text(is).contains(text)) continue;
                is.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, cursor);
                return true;
            }
            throw new Stop(1, "pp: the field changed the text or did not take it. Look with pp texts.");
        }

        /** Pastes the text and puts the old clipboard back. Returns why it did not work, null when it did. */
        String paste(Screen s, String text) throws Exception {
            synchronized (typeLock) {
                Clip clip;
                ClipData old;
                try {
                    clip = new Clip();
                    old = clip.get();
                    // The shell user cannot give a file of another app back to the clipboard.
                    for (int i = 0; old != null && i < old.getItemCount(); i++) if (old.getItemAt(i).getUri() != null) return "the clipboard holds a file";
                    clip.set(ClipData.newPlainText("pp", text));
                } catch (Exception e) { return "the clipboard is closed"; }
                try {
                    ClipData now = clip.get();
                    if (now == null || now.getItemCount() != 1 || !text.contentEquals(str(now.getItemAt(0).getText()))) return "the clipboard did not take the text";
                    AccessibilityNodeInfo field = s.field;
                    String was = text(field);
                    sendKey(s, KeyEvent.KEYCODE_PASTE);
                    if (field == null) { SystemClock.sleep(300); return null; } // a terminal: nothing to compare
                    for (long end = now() + 1500; now() < end; SystemClock.sleep(40)) {
                        String is = text(screen(false).field);
                        if (!is.equals(was) || is.contains(text)) return null;
                    }
                    return "the field did not change";
                } finally {
                    try { if (old != null) clip.set(old); else clip.invoke("clearPrimaryClip", null); }
                    catch (Exception e) { notes.put("pp: could not put the old clipboard back"); }
                }
            }
        }
    }
}
