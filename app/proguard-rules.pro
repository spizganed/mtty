# The app calls nothing by reflection.
# libmeowtty-xbuf.so registers XBuffer.send by name (RegisterNatives).
-keep class com.spizganed.meowtty.XBuffer { native <methods>; }
