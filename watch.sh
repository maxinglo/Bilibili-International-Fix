#!/system/bin/sh
MODDIR=${0%/*}
echo $$ > "$MODDIR/watch.pid"
trap '[ "$(cat "$MODDIR/watch.pid" 2>/dev/null)" != "$$" ] || rm -f "$MODDIR/watch.pid"' EXIT
while sleep 60; do
    if [ -e "$MODDIR/disable" ] || [ -e "$MODDIR/remove" ]; then
        sh "$MODDIR/control.sh" stop
        exit 0
    fi
    apk=$(pm path com.bilibili.app.in 2>&1 | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p' | head -1)
    [ -n "$apk" ] && [ -f "$apk" ] || continue
    fingerprint=$(printf '%s|%s' "$apk" "$(stat -c '%i:%s:%Y' "$apk")")
    [ "$fingerprint" != "$(cat "$MODDIR/fingerprint" 2>/dev/null)" ] || continue
    [ "$fingerprint" != "$(cat "$MODDIR/failed.fingerprint" 2>/dev/null)" ] || continue
    sh "$MODDIR/control.sh" start || echo "$fingerprint" > "$MODDIR/failed.fingerprint"
done
