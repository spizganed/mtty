import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.PixelFormat;
import android.hardware.display.VirtualDisplay;
import android.hardware.display.VirtualDisplayConfig;
import android.media.Image;
import android.media.ImageReader;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.view.Surface;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.security.SecureRandom;
import java.util.concurrent.Executor;

/**
 * A display of a virtual device, made as the adb shell user. On Android 17 it has its own display group and power group,
 * so it keeps running while the phone is locked. It prints "display N" and keeps the display until the process ends.
 * Usage: app_process / LockedDisplay ASSOCIATION_ID W H DPI FLAGS(hex) NAME TAG
 */
public class LockedDisplay {
    // -- the live view: while mtty shows this display, it draws right into a surface of mtty

    static VirtualDisplay display;
    static Surface idle; // where it draws with nobody watching
    static int turn;

    static synchronized int draw(Surface to) { display.setSurface(to); return ++turn; }
    static synchronized void drawIdle(int mine) { if (turn == mine) display.setSurface(idle); }

    /** Opens the socket of the live view and gives its name. Only root and the shell user may ask, so it is reached through adb. */
    static String serveView() throws Exception {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        StringBuilder name = new StringBuilder("ppview-");
        for (byte b : random) name.append(String.format("%02x", b));
        LocalServerSocket ss = new LocalServerSocket(name.toString());
        new Thread(() -> {
            while (true) {
                try { LocalSocket s = ss.accept(); new Thread(() -> view(s)).start(); } catch (IOException e) { return; }
            }
        }).start();
        return name.toString();
    }

    /** One line: the content provider of the app that shows the view, and the token of its surface. "ok" comes back. The view lasts as long as the connection. */
    static void view(LocalSocket s) {
        try (LocalSocket k = s) {
            int uid = k.getPeerCredentials().getUid();
            if (uid != 0 && uid != 2000) return;
            k.setSoTimeout(5000);
            String[] q = new BufferedReader(new InputStreamReader(k.getInputStream())).readLine().split(" ");
            Surface to;
            try { to = surface(q[0], q[1]); } catch (Throwable t) {
                Throwable why = t.getCause() != null ? t.getCause() : t;
                k.getOutputStream().write((why + "\n").getBytes());
                return;
            }
            int mine = draw(to);
            try {
                k.getOutputStream().write("ok\n".getBytes());
                k.setSoTimeout(0);
                while (k.getInputStream().read() >= 0) { }
            } finally {
                drawIdle(mine);
                to.release();
            }
        } catch (Exception ignored) { }
    }

    /** Asks the provider of an app for a surface, as the shell command "content" does: this process is no app that Android knows. */
    static Surface surface(String provider, String token) throws Exception {
        Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Class<?> iam = Class.forName("android.app.IActivityManager");
        IBinder me = new Binder();
        Object holder = iam.getMethod("getContentProviderExternal", String.class, int.class, IBinder.class, String.class).invoke(am, provider, 0, me, "pp");
        if (holder == null) throw new IOException("no provider " + provider);
        try {
            Object p = holder.getClass().getField("provider").get(holder);
            AttributionSource from = new AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build();
            Bundle b = (Bundle) Class.forName("android.content.IContentProvider")
                .getMethod("call", AttributionSource.class, String.class, String.class, String.class, Bundle.class).invoke(p, from, provider, "surface", token, null);
            Surface s = b == null ? null : b.getParcelable("surface", Surface.class);
            if (s == null || !s.isValid()) throw new IOException("the view is gone");
            return s;
        } finally {
            iam.getMethod("removeContentProviderExternalAsUser", String.class, IBinder.class, int.class).invoke(am, provider, me, 0);
        }
    }

    // Holds a bright wakelock for the display, so the screen-off timeout (20 s on some OEM builds) never sleeps its power
    // group. An explicit `cmd power sleep --display-id` still sleeps it. The lock goes when this process ends.
    static void keepAwake(final Context shell, final int displayId) throws Exception {
        Context ctx = new ContextWrapper(shell) {
            public int getDisplayId() { return displayId; }
        };
        Class<?> pmC = Class.forName("android.os.PowerManager");
        Object ipm = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class)
            .invoke(null, Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power"));
        Constructor<?> k = null;
        for (Constructor<?> x : pmC.getDeclaredConstructors()) if (x.getParameterTypes().length == 4) k = x;
        k.setAccessible(true);
        Object pm = k.newInstance(ctx, ipm, null, new Handler(Looper.getMainLooper()));
        Object wl = pmC.getMethod("newWakeLock", int.class, String.class).invoke(pm, 0x0000000a, "pp-display");
        wl.getClass().getMethod("acquire").invoke(wl);
        System.out.println("wakelock " + wl);
    }

    public static void main(String[] args) throws Exception {
        int assoc = Integer.parseInt(args[0]);
        int w = Integer.parseInt(args[1]), h = Integer.parseInt(args[2]), dpi = Integer.parseInt(args[3]);
        int flags = (int) Long.parseLong(args[4], 16);
        Looper.prepareMainLooper();
        Class<?> at = Class.forName("android.app.ActivityThread");
        Constructor<?> c = at.getDeclaredConstructor();
        c.setAccessible(true);
        Object thread = c.newInstance();
        Field cur = at.getDeclaredField("sCurrentActivityThread");
        cur.setAccessible(true);
        cur.set(null, thread);
        Field sys = at.getDeclaredField("mSystemThread");
        sys.setAccessible(true);
        sys.setBoolean(thread, true);
        Method gsc = at.getDeclaredMethod("getSystemContext");
        gsc.setAccessible(true);
        Context system = (Context) gsc.invoke(thread);
        final AttributionSource source = new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
        Context shell = new ContextWrapper(system) {
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public AttributionSource getAttributionSource() { return source; }
            @Override public Context getApplicationContext() { return this; }
        };
        IBinder b = (IBinder) Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "virtualdevice");
        Class<?> ivdm = Class.forName("android.companion.virtual.IVirtualDeviceManager");
        Object svc = Class.forName("android.companion.virtual.IVirtualDeviceManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, b);
        Class<?> vdmC = Class.forName("android.companion.virtual.VirtualDeviceManager");
        Constructor<?> vdmK = vdmC.getDeclaredConstructor(ivdm, Context.class);
        vdmK.setAccessible(true);
        Object vdm = vdmK.newInstance(svc, shell);
        Class<?> pb = Class.forName("android.companion.virtual.VirtualDeviceParams$Builder");
        Object builder = pb.getConstructor().newInstance();
        pb.getMethod("setName", String.class).invoke(builder, "mtty");
        Object params = pb.getMethod("build").invoke(builder);
        Class<?> paramsC = Class.forName("android.companion.virtual.VirtualDeviceParams");
        Object device = vdmC.getMethod("createVirtualDevice", int.class, paramsC).invoke(vdm, assoc, params);
        System.out.println("device " + device.getClass().getMethod("getDeviceId").invoke(device));

        HandlerThread ht = new HandlerThread("frames");
        ht.start();
        ImageReader reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> { Image i = r.acquireLatestImage(); if (i != null) i.close(); }, new Handler(ht.getLooper()));
        VirtualDisplayConfig cfg = new VirtualDisplayConfig.Builder(args[5], w, h, dpi).setSurface(reader.getSurface()).setFlags(flags).build();
        Executor ex = Runnable::run;
        Method cvd = device.getClass().getMethod("createVirtualDisplay", VirtualDisplayConfig.class, Executor.class, VirtualDisplay.Callback.class);
        VirtualDisplay vd = (VirtualDisplay) cvd.invoke(device, cfg, ex, null);
        display = vd; idle = reader.getSurface();
        int displayId = vd.getDisplay().getDisplayId();
        try { System.out.println("view " + serveView()); } catch (Exception e) { System.out.println("no view: " + e); }
        System.out.println("display " + displayId);
        try { keepAwake(shell, displayId); } catch (Throwable t) { System.out.println("keep-awake failed: " + t); }
        Looper.loop();
    }
}
