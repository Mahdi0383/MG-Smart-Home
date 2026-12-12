#!/usr/bin/env python3
"""Patch the pinned python-for-android SDL2 manifest template with MG's native service."""
from pathlib import Path

template = Path(".buildozer/android/platform/python-for-android/pythonforandroid/bootstraps/sdl2/build/templates/AndroidManifest.tmpl.xml")
if not template.is_file():
    raise SystemExit(f"p4a SDL2 manifest template not found: {template}")

text = template.read_text(encoding="utf-8")
marker = 'android:extractNativeLibs="true" >'
service = '''
        <service android:name="com.mg.smarthome.MGSerialService"
                 android:enabled="true"
                 android:exported="false" />
'''
if text.count(marker) != 1:
    raise SystemExit(f"Expected one application insertion marker, found {text.count(marker)}")
if "com.mg.smarthome.MGSerialService" not in text:
    text = text.replace(marker, marker + service, 1)
template.write_text(text, encoding="utf-8")
check = template.read_text(encoding="utf-8")
if check.count('android:name="com.mg.smarthome.MGSerialService"') != 1:
    raise SystemExit("MGSerialService manifest entry validation failed")
print("Patched pinned p4a SDL2 manifest template: MGSerialService declared inside <application>.")
