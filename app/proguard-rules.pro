# The app calls nothing by reflection.
# libmtty-xbuf.so registers XBuffer.send by name (RegisterNatives).
-keep class com.spizganed.mtty.XBuffer { native <methods>; }
# libmtty-vt.so (tools/libghostty/shim.c) finds the callback methods by name (GetMethodID).
-keep class com.spizganed.mtty.term.GhosttyNative { *; }
-keep interface com.spizganed.mtty.term.GhosttyNative$Callbacks { *; }
# sherpa-onnx reads the fields of its config classes by name (JNI).
-keep class com.k2fsa.sherpa.onnx.** { *; }
