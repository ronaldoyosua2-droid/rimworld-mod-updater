adb shell settings put global hide_error_dialogs 1
adb shell am force-stop com.google.android.apps.nexuslauncher
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant com.ronald.rimmodupdater android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +com.ronald.rimmodupdater
adb shell am instrument -w com.ronald.rimmodupdater.test/androidx.test.runner.AndroidJUnitRunner
adb logcat -d -s AndroidRuntime:E | tail -30
adb exec-out "run-as com.ronald.rimmodupdater cat files/result.txt"
adb exec-out "run-as com.ronald.rimmodupdater tar -C files -cf - ." > shots.tar
ls -l shots.tar
echo ZIPB64_BEGIN; base64 -w0 shots.tar; echo; echo ZIPB64_END
