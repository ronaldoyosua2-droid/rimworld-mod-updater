P=com.ronald.rimmodupdater
timeout 30 adb shell settings put global hide_error_dialogs 1
timeout 30 adb shell am force-stop com.google.android.apps.nexuslauncher
timeout 120 adb install -r app/build/outputs/apk/debug/app-debug.apk
timeout 120 adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
timeout 30 adb shell pm grant $P android.permission.POST_NOTIFICATIONS
timeout 30 adb shell dumpsys deviceidle whitelist +$P
for T in pkg camera; do
  echo "== $T $(date +%T)"
  timeout 150 adb shell am instrument -w -e class $P.ActiveShots#$T $P.test/androidx.test.runner.AndroidJUnitRunner || { echo "TIMEOUT Exception $T"; timeout 20 adb shell "run-as $P kill -3 \$(pidof $P)"; sleep 3; timeout 20 adb logcat -d | tail -150; }
done
timeout 30 adb logcat -d -s AndroidRuntime:E T72:I | tail -60
timeout 60 adb exec-out "run-as $P sh -c 'cd files && tar -cf - *.jpg *.txt'" > shots.tar
ls -l shots.tar
echo ZIPB64_BEGIN; base64 -w0 shots.tar; echo; echo ZIPB64_END
