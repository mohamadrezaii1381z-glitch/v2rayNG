# Looked up by name from JNI_OnLoad.
-keep class com.hardvpn.openvpn.OpenVpnClient { native <methods>; }
-keep interface com.hardvpn.openvpn.OpenVpnClient$Callback { *; }
-keepclassmembers class * implements com.hardvpn.openvpn.OpenVpnClient$Callback { *; }
