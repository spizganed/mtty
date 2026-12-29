# The app calls nothing by reflection.
# libmtty-xbuf.so registers XBuffer.send by name (RegisterNatives).
-keep class com.spizganed.mtty.XBuffer { native <methods>; }
-keep class com.spizganed.mtty.platform.TinyAsrNative { native <methods>; }
# libmtty-vt.so (tools/libghostty/shim.c) finds the callback methods by name (GetMethodID).
-keep class com.spizganed.mtty.term.GhosttyNative { *; }
-keep interface com.spizganed.mtty.term.GhosttyNative$Callbacks { *; }
# libsherpa-onnx-jni.so reads the config classes and makes the result by name (JNI).
-keep class com.k2fsa.sherpa.onnx.** { *; }
