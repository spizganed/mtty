# The app calls nothing by reflection.
# libmtty-xbuf.so registers XBuffer.send by name (RegisterNatives).
-keep class com.spizganed.mtty.XBuffer { native <methods>; }
# libmtty-vt.so (tools/libghostty/shim.c) finds the callback methods by name (GetMethodID).
-keep class com.spizganed.mtty.term.GhosttyNative { *; }
-keep interface com.spizganed.mtty.term.GhosttyNative$Callbacks { *; }
# libmoonshine-jni.so calls ai.moonshine.voice classes and fields by name (JNI).
-keep class ai.moonshine.voice.** { *; }
