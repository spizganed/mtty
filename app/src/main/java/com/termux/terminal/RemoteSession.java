package com.termux.terminal;

import java.util.Arrays;

/**
 * MeowTTY addition: a session whose process runs elsewhere (agentd).
 * Terminal bytes come in through {@link #feed(byte[])}. Keys and size changes go out through the {@link Sink}.
 */
public class RemoteSession extends TerminalSession {

    public interface Sink {
        void keys(byte[] data);

        void resize(int columns, int rows);
    }

    private final Sink mSink;

    public RemoteSession(Integer transcriptRows, TerminalSessionClient client, Sink sink) {
        super("", "", new String[0], new String[0], transcriptRows, client);
        mSink = sink;
        mShellPid = Integer.MAX_VALUE; // no local process; keeps isRunning() true
    }

    @Override
    public void initializeEmulator(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        mEmulator = new TerminalEmulator(this, columns, rows, cellWidthPixels, cellHeightPixels, mTranscriptRows, mClient);
        mSink.resize(columns, rows);
    }

    @Override
    public void updateSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (mEmulator == null) {
            initializeEmulator(columns, rows, cellWidthPixels, cellHeightPixels);
        } else {
            mEmulator.resize(columns, rows, cellWidthPixels, cellHeightPixels);
            mSink.resize(columns, rows);
        }
    }

    @Override
    public void write(byte[] data, int offset, int count) {
        mSink.keys(Arrays.copyOfRange(data, offset, offset + count));
    }

    /** Call on the main thread. */
    public void feed(byte[] data) {
        if (mEmulator == null) return;
        long t0 = TermPerf.enabled ? System.nanoTime() : 0;
        mEmulator.append(data, data.length);
        notifyScreenUpdate();
        if (TermPerf.enabled) TermPerf.parse(System.nanoTime() - t0, data.length);
    }

    @Override
    public void finishIfRunning() {
    }

    @Override
    public String getCwd() {
        return null;
    }
}
