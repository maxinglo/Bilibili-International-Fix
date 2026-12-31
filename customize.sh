SKIPUNZIP=0
ui_print '━━━━━━━━━━━━━━━━━━━━━━━━━━━━'
ui_print '  B站国际版修复 · Maxing'
ui_print '  是否启用原生竖屏模式？'
ui_print '  [1] 音量加  启用，保留竖屏流、标签和按钮'
ui_print '  [2] 音量减  关闭，使用普通详情页，隐藏竖屏标签和按钮'
ui_print '  两项都修复请求并过滤含 ad_info 的首页推荐。'
ui_print '  终端可输入 1 或 2 并回车，输入 0 取消。'
ui_print '  请在 60 秒内选择，超时取消安装。'
ui_print '━━━━━━━━━━━━━━━━━━━━━━━━━━━━'
mode=$(/system/bin/sh "$MODPATH/choose.sh") || abort '未完成选择，已取消安装。'
case "$mode" in
    native) label='已启用原生竖屏模式' ;;
    standard) label='已关闭竖屏模式，使用普通详情页' ;;
    *) abort '选择无效，已取消安装。' ;;
esac
printf '%s\n' "$mode" > "$MODPATH/playback.mode" || abort '无法保存播放选项。'
ui_print "$label"
sed -i "s/^description=.*/description=$label。修复请求并过滤含 ad_info 的首页推荐。应用更新后自动检测并重建。/" "$MODPATH/module.prop" || abort '无法更新模块说明。'
ui_print '正在从已安装的国际版重建 APK，请稍候。'
set_perm_recursive "$MODPATH" 0 0 0755 0644
for script in control.sh service.sh watch.sh uninstall.sh action.sh; do
    set_perm "$MODPATH/$script" 0 0 0755
done
set_perm "$MODPATH/patcher.dex" 0 0 0444
sh "$MODPATH/control.sh" prepare || abort '重建失败，原应用保留。请检查 build.log。'
ui_print 'APK 已重建并通过校验。重启后生效。'
