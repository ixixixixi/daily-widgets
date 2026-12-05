#!/usr/bin/env python3
"""Gradle 매니페스트 머저 대체 (수동 빌드용).

앱 매니페스트에 라이브러리 AAR 매니페스트에서 병합돼야 할 항목을 주입한다.
주입 내용은 실제 Gradle 빌드본(1.0.0)의 병합 매니페스트와 대조해 맞춘 것이다.
사용법: merge_manifest.py <app AndroidManifest.xml> <출력 경로> <패키지명>
"""
import sys

src, out, pkg = sys.argv[1], sys.argv[2], sys.argv[3]
s = open(src, encoding="utf-8").read()

s = s.replace("<manifest ", f'<manifest package="{pkg}" ', 1)
# Gradle이 build.gradle에서 주입하는 uses-sdk (app/build.gradle: minSdk 28, targetSdk 34)
if "<uses-sdk" not in s:
    s = s.replace("<application ",
        '<uses-sdk android:minSdkVersion="28" android:targetSdkVersion="34"/>\n  <application ', 1)
s = s.replace("${applicationId}", pkg)

# 앱 매니페스트의 INTERNET 선언 자리에서 라이브러리 병합 권한들을 주입한다.
# v1.1.8까지는 INTERNET을 tools:node="remove"로 제거했지만, v1.1.9부터는 주차
# 정적 지도(OSM 타일) 수신에 실제로 쓰므로 INTERNET도 함께 남긴다.
s = s.replace(
    '<uses-permission android:name="android.permission.INTERNET"/>',
    f'''<permission android:name="{pkg}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" android:protectionLevel="signature"/>
  <uses-permission android:name="{pkg}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"/>
  <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE"/>
  <uses-permission android:name="android.permission.INTERNET"/>''')

s = s.replace("<application ",
    '<application android:appComponentFactory="androidx.core.app.CoreComponentFactory" '
    'android:debuggable="true" android:extractNativeLibs="true" ', 1)

library_components = '''
    <service android:name="com.google.mlkit.common.internal.MlKitComponentDiscoveryService" android:directBootAware="true" android:exported="false" tools:targetApi="n">
      <meta-data android:name="com.google.firebase.components:com.google.mlkit.vision.text.internal.TextRegistrar" android:value="com.google.firebase.components.ComponentRegistrar"/>
      <meta-data android:name="com.google.firebase.components:com.google.mlkit.vision.common.internal.VisionCommonRegistrar" android:value="com.google.firebase.components.ComponentRegistrar"/>
      <meta-data android:name="com.google.firebase.components:com.google.mlkit.common.internal.CommonComponentRegistrar" android:value="com.google.firebase.components.ComponentRegistrar"/>
    </service>
    <provider android:name="com.google.mlkit.common.internal.MlKitInitProvider" android:authorities="''' + pkg + '''.mlkitinitprovider" android:exported="false" android:initOrder="99"/>
    <activity android:name="com.google.android.gms.common.api.GoogleApiActivity" android:theme="@android:style/Theme.Translucent.NoTitleBar" android:exported="false"/>
    <meta-data android:name="com.google.android.gms.version" android:value="@integer/google_play_services_version"/>
    <provider android:name="androidx.startup.InitializationProvider" android:authorities="''' + pkg + '''.androidx-startup" android:exported="false">
      <meta-data android:name="androidx.emoji2.text.EmojiCompatInitializer" android:value="androidx.startup"/>
      <meta-data android:name="androidx.lifecycle.ProcessLifecycleInitializer" android:value="androidx.startup"/>
      <meta-data android:name="androidx.profileinstaller.ProfileInstallerInitializer" android:value="androidx.startup"/>
    </provider>
    <receiver android:name="androidx.profileinstaller.ProfileInstallReceiver" android:directBootAware="false" android:enabled="true" android:exported="true" android:permission="android.permission.DUMP">
      <intent-filter><action android:name="androidx.profileinstaller.action.INSTALL_PROFILE"/></intent-filter>
      <intent-filter><action android:name="androidx.profileinstaller.action.SKIP_FILE"/></intent-filter>
      <intent-filter><action android:name="androidx.profileinstaller.action.SAVE_PROFILE"/></intent-filter>
      <intent-filter><action android:name="androidx.profileinstaller.action.BENCHMARK_OPERATION"/></intent-filter>
    </receiver>
    <service android:name="com.google.android.datatransport.runtime.backends.TransportBackendDiscovery" android:exported="false">
      <meta-data android:name="backend:com.google.android.datatransport.cct.CctBackendFactory" android:value="cct"/>
    </service>
    <service android:name="com.google.android.datatransport.runtime.scheduling.jobscheduling.JobInfoSchedulerService" android:exported="false" android:permission="android.permission.BIND_JOB_SERVICE"/>
    <receiver android:name="com.google.android.datatransport.runtime.scheduling.jobscheduling.AlarmManagerSchedulerBroadcastReceiver" android:exported="false"/>
  </application>'''

s = s.replace("</application>", library_components, 1)
open(out, "w", encoding="utf-8").write(s)
print(f"merged manifest written: {out}")
