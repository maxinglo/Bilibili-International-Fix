#!/system/bin/sh
set -o pipefail
MODDIR=${0%/*}
PKG=com.bilibili.app.in
BUILDER_REV=12
BB=/data/adb/ksu/bin/busybox
[ -x "$BB" ] || BB=/data/adb/magisk/busybox
case "$1" in
start|stop|status|prepare)
    [ -x "$BB" ] || { echo 'Root namespace helper unavailable'; exit 1; }
    exec "$BB" nsenter -t 1 -m -- /system/bin/sh "$MODDIR/control.sh" "global-$1"
    ;;
esac
read_apk_sha256() { sha256sum "$1" | cut -d ' ' -f 1; }
valid_apk_path() {
    case "$1" in /data/app/*/com.bilibili.app.in-*/base.apk) return 0 ;; *) return 1 ;; esac
}
state() { echo "$1" > "$MODDIR/status.txt"; echo "$1"; }
installed_apk_path() { pm path "$PKG" 2>&1 | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p' | head -1; }
cleanup_view() {
    if [ "$VIEW_MOUNTED" = 1 ]; then umount -l "$MODDIR/.source-view"; fi
    rmdir "$MODDIR/.source-view" 2>/dev/null
    rm -f "$MODDIR/base.modified.apk.new" "$MODDIR/generated.sh.new" "$MODDIR/generated.sh.new.report"
    rmdir "$MODDIR/.apply-lock" 2>/dev/null
}
active_status() {
    case "$CACHED_PLAYBACK" in
        native) state 'active: request fixes enabled, ad_info=filtered, playback=native' ;;
        standard) state 'active: request fixes enabled, ad_info=filtered, playback=standard, story button and badges hidden' ;;
        *) state 'Playback mode missing. Reinstall to choose.'; return 1 ;;
    esac
}
prepare_apk() {
    mode=$(cat "$MODDIR/playback.mode" 2>/dev/null)
    case "$mode" in
        native|standard) ;;
        *) state 'Playback mode invalid. Reinstall to choose.'; return 1 ;;
    esac
    apk=$(installed_apk_path)
    valid_apk_path "$apk" && [ -f "$apk" ] || { state 'International app not installed'; return 1; }
    mkdir -p "$MODDIR/.source-view" || return 1
    # Non-recursive parent bind exposes the original base.apk underneath an existing file mount.
    mount -o bind "${apk%/*}" "$MODDIR/.source-view" || { state 'Cannot access original APK'; return 1; }
    VIEW_MOUNTED=1
    source="$MODDIR/.source-view/base.apk"
    source_sha=$(read_apk_sha256 "$source")
    ORIGINAL_SHA= PATCHED_SHA= CACHED_BUILDER_REV= CACHED_PLAYBACK=
    [ ! -f "$MODDIR/generated.sh" ] || . "$MODDIR/generated.sh"
    if [ "$mode" = "$CACHED_PLAYBACK" ] && [ "$source_sha" = "$ORIGINAL_SHA" ] && [ "$CACHED_BUILDER_REV" = "$BUILDER_REV" ] && [ -f "$MODDIR/base.modified.apk" ] && [ "$(read_apk_sha256 "$MODDIR/base.modified.apk")" = "$PATCHED_SHA" ]; then
        umount -l "$MODDIR/.source-view" || return 1
        VIEW_MOUNTED=0
        return 0
    fi
    state 'Rebuilding APK from installed request models'
    chmod 0444 "$MODDIR/patcher.dex" || return 1
    dalvikvm -Xmx768m -cp "$MODDIR/patcher.dex" local.bili.MobiPatcher "$source" "$MODDIR/base.modified.apk.new" "$MODDIR/generated.sh.new" "$MODDIR/patcher.dex" "$mode" > "$MODDIR/build.log" 2>&1 || {
        state 'Unsupported APK or build failed; original app preserved. See build.log'
        return 1
    }
    [ "$(read_apk_sha256 "$source")" = "$source_sha" ] || { state 'APK changed during rebuild; retry later'; return 1; }
    . "$MODDIR/generated.sh.new"
    [ "$ORIGINAL_SHA" = "$source_sha" ] && [ "$(read_apk_sha256 "$MODDIR/base.modified.apk.new")" = "$PATCHED_SHA" ] || { state 'Rebuild verification failed'; return 1; }
    echo "CACHED_PLAYBACK=$mode" >> "$MODDIR/generated.sh.new" || return 1
    echo "CACHED_BUILDER_REV=$BUILDER_REV" >> "$MODDIR/generated.sh.new"
    chown 1000:1000 "$MODDIR/base.modified.apk.new" || return 1
    chmod 0644 "$MODDIR/base.modified.apk.new" || return 1
    chcon u:object_r:apk_data_file:s0 "$MODDIR/base.modified.apk.new" || return 1
    touch -r "$source" "$MODDIR/base.modified.apk.new" || return 1
    mv -f "$MODDIR/base.modified.apk.new" "$MODDIR/base.modified.apk" || return 1
    mv -f "$MODDIR/generated.sh.new.report" "$MODDIR/patch-report.txt" || return 1
    mv -f "$MODDIR/generated.sh.new" "$MODDIR/generated.sh" || return 1
    umount -l "$MODDIR/.source-view" || return 1
    VIEW_MOUNTED=0
    state 'APK rebuilt successfully'
}
stop_active_mount() {
    old_apk=$(cat "$MODDIR/target" 2>/dev/null)
    old_sha=$(cat "$MODDIR/mounted.sha" 2>/dev/null)
    if valid_apk_path "$old_apk" && [ -f "$old_apk" ] && grep -Fq " $old_apk " /proc/self/mountinfo; then
        [ "$(read_apk_sha256 "$old_apk")" = "$old_sha" ] || { state 'Unexpected mount; restore skipped'; return 1; }
        umount -l "$old_apk" || { state 'Unmount failed'; return 1; }
    fi
}
case "$1" in
global-prepare|global-start)
    [ ! -e "$MODDIR/disable" ] && [ ! -e "$MODDIR/remove" ] || exit 0
    mkdir "$MODDIR/.apply-lock" 2>/dev/null || exit 0
    VIEW_MOUNTED=0
    trap cleanup_view EXIT
    prepare_apk || exit 1
    [ "$1" != global-prepare ] || exit 0
    . "$MODDIR/generated.sh"
    apk=$(installed_apk_path)
    valid_apk_path "$apk" && [ -f "$apk" ] || exit 1
    current=$(read_apk_sha256 "$apk")
    if [ "$current" != "$PATCHED_SHA" ] || [ "$(stat -c '%d:%i' "$apk")" != "$(stat -c '%d:%i' "$MODDIR/base.modified.apk")" ]; then
        old_target=$(cat "$MODDIR/target" 2>/dev/null)
        old_mounted_sha=$(cat "$MODDIR/mounted.sha" 2>/dev/null)
        if [ "$current" != "$ORIGINAL_SHA" ] && [ "$current" != "$PATCHED_SHA" ]; then
            [ "$apk" = "$old_target" ] && [ "$current" = "$old_mounted_sha" ] && grep -Fq " $apk " /proc/self/mountinfo || { state 'Installed APK changed after rebuild; retry later'; exit 1; }
        fi
        am force-stop "$PKG" 2>&1 | cat || exit 1
        stop_active_mount || exit 1
        mount -o bind "$MODDIR/base.modified.apk" "$apk" || { state 'Bind mount failed'; exit 1; }
    fi
    echo "$apk" > "$MODDIR/target"
    echo "$PATCHED_SHA" > "$MODDIR/mounted.sha"
    printf '%s|%s\n' "$apk" "$(stat -c '%i:%s:%Y' "$apk")" > "$MODDIR/fingerprint"
    rm -f "$MODDIR/failed.fingerprint"
    active_status
    ;;
global-stop)
    am force-stop "$PKG" 2>&1 | cat || exit 1
    stop_active_mount || exit 1
    rm -f "$MODDIR/fingerprint"
    state inactive
    ;;
global-status)
    [ ! -f "$MODDIR/generated.sh" ] || . "$MODDIR/generated.sh"
    apk=$(installed_apk_path)
    if valid_apk_path "$apk" && [ -f "$apk" ] && [ -n "$PATCHED_SHA" ] && [ "$(read_apk_sha256 "$apk")" = "$PATCHED_SHA" ]; then
        active_status
    else
        state inactive
    fi
    ;;
*) echo 'Usage: control.sh start|stop|status|prepare'; exit 1 ;;
esac
