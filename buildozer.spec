[app]
title = MG Smart Home
package.name = mgsmarthome
package.domain = com.mg
source.dir = .
source.include_exts = py,kv,png,jpg,atlas,txt,ttf
version = 1.0.0
requirements = python3,kivy,pyjnius,arabic-reshaper,python-bidi
orientation = portrait
fullscreen = 0

android.api = 35
android.minapi = 23
android.ndk = 25b
android.sdk_path = /usr/local/lib/android/sdk
android.ndk_path = /usr/local/lib/android/sdk/ndk/25.1.8937393
android.archs = arm64-v8a
android.permissions = (name=android.permission.BLUETOOTH;maxSdkVersion=32),(name=android.permission.BLUETOOTH_ADMIN;maxSdkVersion=30),android.permission.BLUETOOTH_CONNECT,android.permission.BLUETOOTH_SCAN,android.permission.RECORD_AUDIO
android.add_src = android_src
android.accept_sdk_license = True
android.skip_update = True
p4a.branch = v2024.01.21
# Register the native bound serial service in the final AndroidManifest.xml.
p4a.extra_args = --native-service com.mg.smarthome.MGSerialService

[buildozer]
log_level = 2
warn_on_root = 1
