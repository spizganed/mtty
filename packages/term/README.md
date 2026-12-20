# mtty-term

The terminal core of [mtty](https://github.com/spizganed/mtty): an Android view on libghostty-vt (the VT core), and the
key encoding. It is an Android library (Gradle module `:term`, package `com.spizganed.mtty.term`) with no import of app
code. New features come from the specs only (xterm ctlseqs, vt100.net, the Kitty docs, the Unicode data).

## Use and build

This repo builds only inside mtty: mtty holds it as the git submodule `term/` and uses it as
`implementation(project(":term"))`. The JNI shim of libghostty-vt (`tools/libghostty/` in mtty) and the script that
makes the box drawing table (`tools/gen-box.py` in mtty) also live in mtty.

## Test

In the mtty repo: `sh gradlew :term:testDebugUnitTest` (95 tests). The core tests need the host build of the shim
once: `sh tools/libghostty/build.sh host`. Without it they skip.

How it works: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## License

Apache-2.0 (`LICENSE`). A copy keeps the `NOTICE` file and the credit; a fork has its own name.
