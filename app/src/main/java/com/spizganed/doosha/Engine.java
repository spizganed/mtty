package com.spizganed.doosha;

import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.os.ParcelFileDescriptor;
import java.io.*;
import java.util.List;

/** Public wrapper around Doosha native 48 kHz engine + text rules for mtty Voice Mode. */
public final class Engine {
    static { System.loadLibrary("doosha"); }
    public static native long load(int fd, long offset, long length);
    public static native void free(long h);
    public static native void reset(long h);
    public static native boolean start(long h, int[] ids, int tail, long seed);
    public static native int next(long h, short[] pcm);

    public final long handle;
    public final Tokens tokens;

    public Engine(AssetManager a) throws IOException {
        this(a, null);
    }

    public Engine(AssetManager a, File modelFile) throws IOException {
        try (InputStream t = a.open("doosha/tokens.txt")) { tokens = new Tokens(t); }
        try (InputStream u = a.open("doosha/units.txt")) { Numbers.load(u); }
        if (modelFile != null && modelFile.isFile()) {
            try (ParcelFileDescriptor f = ParcelFileDescriptor.open(modelFile, ParcelFileDescriptor.MODE_READ_ONLY)) {
                handle = load(f.getFd(), 0, modelFile.length());
            }
        } else {
            try (AssetFileDescriptor f = a.openFd("doosha/model.bin")) {
                handle = load(f.getParcelFileDescriptor().getFd(), f.getStartOffset(), f.getLength());
            }
        }
        if (handle == 0) throw new IOException("Doosha failed to load model.bin.");
    }

    public List<String> sentences(String text) {
        return Text.sentences(text, s -> tokens.encode(s).length);
    }

    public int[] encode(String s) {
        return tokens.encode(s);
    }

    public void close() {
        free(handle);
    }
}
