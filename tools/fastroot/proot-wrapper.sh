#!/system/bin/sh
# Example for FR_PROOT: runs one static program under proot, in the root FR_ROOT. Usage: <this> <path in the root> <args>
# NL is the native library directory of the app (it holds libproot.so, libproot-loader.so, libtalloc.so).
NL=${NL:?set NL}
export LD_LIBRARY_PATH=$NL PROOT_LOADER=$NL/libproot-loader.so PROOT_TMP_DIR=$FR_ROOT/tmp
case $PWD in "$FR_ROOT"*) W=${PWD#"$FR_ROOT"} ;; *) W=/ ;; esac
exec "$NL/libproot.so" -r "$FR_ROOT" -0 --link2symlink -w "${W:-/}" -b /proc -b /dev -b /sys "$@"
