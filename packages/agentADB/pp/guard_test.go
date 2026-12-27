package pp

import (
	"strings"
	"testing"
)

func TestTheGuardOfAdb(t *testing.T) {
	mine := func(p string) bool { return strings.HasPrefix(p, "com.my.app") }
	for _, c := range []string{
		"", "devices", "-s emulator-5554 install -r a b.apk", "install app.apk", "logcat -d -t 50", "push a /sdcard/b", "pull /sdcard/b", "tcpip 5555", "connect localhost:5555",
		"shell getprop ro.build.version.sdk", "shell pm list packages", "shell dumpsys activity activities", "shell pidof com.other", "shell cat /sdcard/input.txt",
		"shell ls /sdcard/screencap", "shell echo monkey business", "shell settings get system font_scale", "shell am broadcast -a X", "shell wm size", "shell cmd display get-displays",
		"shell am force-stop com.my.app", "shell pm clear com.my.app.dev", "uninstall com.my.app", "shell pm grant com.my.app android.permission.CAMERA", "exec-out run-as com.my.app cat x",
		"shell grep input file", "shell -T date",
	} {
		if no := guardAdb(strings.Fields(c), mine); no != "" {
			t.Errorf("adb %s: refused: %s", c, no)
		}
	}
	for c, want := range map[string]string{
		"shell input tap 1 2": "pp tap", "-s x shell input keyevent 4": "pp tap", "shell cmd input tap 1 2": "pp tap", "shell uiautomator dump": "pp texts", "exec-out screencap -p": "pp shot",
		"shell screenrecord /sdcard/a.mp4": "pp shot", "shell monkey -p com.my.app 1": "pp open", "shell am start -n com.my.app/.Main": "pp open", "shell /system/bin/input tap 1 2": "pp tap",
		"shell sleep 1; input tap 1 2": "pp tap", "shell sh -c 'input tap 1 2'": "pp tap", "shell X=1 input tap 1 2": "pp tap", "shell true && screencap -p": "pp shot",
		"shell settings put system x 1": "changes the phone", "shell wm size 100x100": "changes the phone", "shell svc wifi disable": "changes the phone", "reboot": "changes the phone",
		"kill-server": "other agents", "shell am force-stop com.other.app": "not an app of this project", "shell pm clear com.other.app": "not an app of this project",
		"uninstall com.other.app": "not an app of this project", "shell cmd package uninstall com.other.app": "not an app of this project", "shell": "give the command", "shell -T": "give the command",
	} {
		if no := guardAdb(strings.Fields(c), mine); !strings.Contains(no, want) {
			t.Errorf("adb %s: %q, want %q", c, no, want)
		}
	}
	// One word with the whole script, as agents write it.
	if no := guardAdb([]string{"shell", "cd /sdcard && input swipe 1 2 3 4"}, mine); !strings.Contains(no, "pp swipe") {
		t.Error(no)
	}
}

func TestEachCommandHasItsHelp(t *testing.T) {
	for _, c := range strings.Fields(commands) {
		if c != "version" && !strings.HasPrefix(helps[c], c) && !strings.HasPrefix(helps[c], c+" ") {
			t.Errorf("no help for %s", c)
		}
	}
}
