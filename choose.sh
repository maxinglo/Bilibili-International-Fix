#!/system/bin/sh
# 每次安装都由安装者明确选择竖屏模式。终端可输入数字，管理器可用音量键，不设默认选项。
dir=${0%/*}
fifo="$dir/.volume-$$"
pids=""
finish() {
    for pid in $pids; do kill -9 "$pid" 2>/dev/null; done
    for pid in $pids; do wait "$pid" 2>/dev/null; done
    rm -f "$fifo"
}
trap finish EXIT
trap 'exit 1' INT TERM HUP
umask 077
mkfifo "$fifo" || exit 1
exec 3<>"$fifo" || exit 1
nodes=$(/system/bin/getevent -lp 2>/dev/null | awk '
    /^add device/ { node=$NF }
    /KEY_VOLUMEUP|KEY_VOLUMEDOWN/ && node ~ /^\/dev\/input\/event[0-9]+$/ && !seen[node]++ { print node }
')
for node in $nodes; do
    /system/bin/getevent -ql "$node" </dev/null >"$fifo" 2>/dev/null 3>&- &
    pids="$pids $!"
done
end=$((SECONDS+60))
while [ "$SECONDS" -lt "$end" ]; do
    if read -r -t 1 answer; then
        case "$answer" in
            1) echo native; exit 0 ;;
            2) echo standard; exit 0 ;;
            0) exit 2 ;;
        esac
    fi
    if read -r -t 1 type key action extra <&3; then
        case "$type $key $action" in
            "EV_KEY KEY_VOLUMEUP DOWN") echo native; exit 0 ;;
            "EV_KEY KEY_VOLUMEDOWN DOWN") echo standard; exit 0 ;;
        esac
    fi
done
exit 1
