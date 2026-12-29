package com.spizganed.doosha;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/** The text rules of the voice Doosha (github.com/spizganed/doosha): chat and code as words that a voice can read. */
public final class Rules {
    private final Tokens tokens;

    public Rules(InputStream pieces, InputStream units) throws IOException {
        tokens = new Tokens(pieces);
        Numbers.load(units);
    }

    public List<String> sentences(String text) { return Text.sentences(text, s -> tokens.encode(s).length); }
}
