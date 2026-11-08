# The app calls nothing by reflection.
# libmeowtty-xbuf.so registers XBuffer.send by name (RegisterNatives).
-keep class com.spizganed.meowtty.XBuffer { native <methods>; }
# libmeowtty-vt.so (tools/libghostty/shim.c) finds the callback methods by name (GetMethodID).
-keep class com.spizganed.meowtty.term.GhosttyNative { *; }
-keep interface com.spizganed.meowtty.term.GhosttyNative$Callbacks { *; }
