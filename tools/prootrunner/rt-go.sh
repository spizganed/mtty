# Dev: (re)start the loopback server and the log listener for the proot runner, then start the runner.
pkill -f 'http.server 8899'
pkill -f 'ncat -lk 127.0.0.1 9999'
cd ~/rt || exit 1
: > log.txt
nohup python3 -m http.server 8899 --bind 127.0.0.1 >/dev/null 2>&1 &
nohup ncat -lk 127.0.0.1 9999 >> log.txt 2>&1 &
sleep 1
adb shell am force-stop com.spizganed.prootrunner
adb shell am start -n com.spizganed.prootrunner/t.Main >/dev/null
