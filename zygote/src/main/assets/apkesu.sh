#!/system/bin/sh

# ref: https://github.com/PerformanC/ReZygisk/blob/main/module/src/rezygisk.sh

set -e

# INFO: This script gets moved to /data/adb/post-fs-data.d/apkesu.sh

# INFO: This script is utilized so that when ApkeSU is disabled, it still can clean up its
#         module.prop, making it not have traces of its old status.

MODDIR=/data/adb/modules/apkesu_zygisk
ACTION="$MODDIR/action.sh"
ACTION_BAK="$MODDIR/action.sh.bak"
DISABLE="$MODDIR/disable"

# INFO: Resets ApkeSU's module.prop to its default state which is saved upon installation.
if [ -f "$MODDIR/module.prop.bak" ]; then
    cp "$MODDIR/module.prop.bak" "$MODDIR/module.prop"
fi

if [ -f "$DISABLE" ]; then
    if [ -f "$ACTION" ] && [ ! -f "$ACTION_BAK" ]; then
        mv "$ACTION" "$ACTION_BAK"
    fi
else
    if [ -f "$ACTION_BAK" ] && [ ! -f "$ACTION" ]; then
        mv "$ACTION_BAK" "$ACTION"
    fi

    (
        sleep 5

        try=1
        while [ "$try" -le 10 ]; do
            STATUS_FILE=$(printf '%s' /data/misc/hide_my_applist_*/status.json)
            [ -n "$STATUS_FILE" ] && [ -s "$STATUS_FILE" ] && break
            sleep 1
            try=$((try + 1))
        done

        sh "$MODDIR/update_desc.sh"
    ) &
fi

# ============================================================
# SUSFS 开机自动挂载（仅当用户在本 App 打开「开机自动挂载」开关时）
# 标记文件与下发脚本均由 App 写入 /data/adb/susfs4ksu/ 数据区。
# boot-completed 阶段由 Root 管理器以 root 执行本脚本，故可直接 sh。
# 只做内存态 add_sus_path + 可选 insmod + 写数据区配置，不触碰任何分区。
# ============================================================
AUTOLOAD_FLAG=/data/adb/susfs4ksu/autoload.enable
AUTOLOAD_SCRIPT=/data/adb/susfs4ksu/apkesu_autoload.sh
if [ -f "$AUTOLOAD_FLAG" ] && [ -f "$AUTOLOAD_SCRIPT" ] && [ ! -f "$DISABLE" ]; then
    # 稍等系统服务与 ksu_susfs 就绪，再执行保存的下发脚本
    (
        sleep 8
        try=1
        while [ "$try" -le 10 ]; do
            BIN=''
            for b in /data/adb/ksu/bin/ksu_susfs /data/adb/modules/apkesu_zygisk/susfs4ksu/ksu_susfs /data/adb/modules/apkesu_zygisk/susfs4ksu/tools/ksu_susfs_arm64 /data/adb/modules/susfs4ksu/ksu_susfs /data/adb/susfs4ksu/ksu_susfs; do
                [ -x "$b" ] && BIN="$b" && break
            done
            [ -n "$BIN" ] && break
            sleep 2
            try=$((try + 1))
        done
        sh "$AUTOLOAD_SCRIPT" >/data/adb/susfs4ksu/apkesu_autoload.log 2>&1 || true
    ) &
fi

true
