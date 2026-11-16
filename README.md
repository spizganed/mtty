# meowtty-term

The terminal core of MeowTTY: a view on libghostty-vt (the VT core), key encoding and an Android view.
It is an Android library (Gradle module `:term`, package `com.spizganed.meowtty.term`).
It has no import of app code. New features come from the specs only (xterm ctlseqs, vt100.net, Kitty docs, Unicode data).

## Use

MeowTTY includes it as a git submodule at `term/` and as `implementation(project(":term"))`.

## Test

Run `sh gradlew :term:testDebugUnitTest` in the MeowTTY repo (100 tests). The core tests need the host build of the library: `sh tools/libghostty/build.sh host` (once).

## License

Apache-2.0 (`LICENSE`). A copy keeps the `NOTICE` file and the credit; a fork has its own name.
The repo is private until the public release of MeowTTY.
