#!/system/bin/sh
# chroot_guest.sh — root 通道内的挂载 + chroot 入口
# 用法: chroot_guest.sh <root> <binds-file> <env-file> <guest命令...>
#       末尾参数为 --umount 时只做卸载
set -u
R=$1
BINDS=$2
ENVF=$3
shift 3

# ---- 卸载模式 ----
if [ "${1:-}" = "--umount" ]; then
  for m in "$R/dev/pts" "$R/tmp" "$R/run" "$R/dev" "$R/proc" "$R/sys"; do
    mountpoint -q "$m" 2>/dev/null && umount "$m" 2>/dev/null
  done
  [ -f "$BINDS" ] && while read -r spec; do
    [ -z "$spec" ] && continue
    case "$spec" in
      *:*) dst=$R/${spec##*:} ;;
      *) dst=$R$spec ;;
    esac
    mountpoint -q "$dst" 2>/dev/null && umount "$dst" 2>/dev/null
  done < "$BINDS"
  exit 0
fi

# ---- 基础挂载(幂等) ----
mountpoint -q "$R/proc" 2>/dev/null || mount -t proc proc "$R/proc"
mountpoint -q "$R/sys" 2>/dev/null || mount -t sysfs sysfs "$R/sys"
mountpoint -q "$R/dev" 2>/dev/null || mount -o bind /dev "$R/dev"
mkdir -p "$R/dev/pts" "$R/tmp" "$R/run" "$R/tmp/.X11-unix" 2>/dev/null
mountpoint -q "$R/dev/pts" 2>/dev/null || mount -t devpts devpts "$R/dev/pts"
mountpoint -q "$R/tmp" 2>/dev/null || mount -t tmpfs tmpfs "$R/tmp"
mountpoint -q "$R/run" 2>/dev/null || mount -t tmpfs tmpfs "$R/run"

# ---- 自定义 binds(proot 语法) ----
if [ -f "$BINDS" ]; then
  while IFS= read -r spec; do
    [ -z "$spec" ] && continue
    case "$spec" in
      /proc/self/*) continue ;;   # proot 的 fd 映射在 chroot 下无意义
      /dev|/proc|/sys) continue ;; # 已处理
      *:*) src=${spec%:*}; dst=$R/${spec##*:} ;;
      *) src=$spec; dst=$R$spec ;;
    esac
    [ -e "$src" ] || continue
    mkdir -p "$dst" 2>/dev/null
    mountpoint -q "$dst" 2>/dev/null || mount -o bind "$src" "$dst" 2>/dev/null
  done < "$BINDS"
fi

# ---- 遮罩 DRM 节点: gamescope 走 Wayland 后端(与 proot 模式一致), Turnip 走 kgsl 不受影响 ----
if [ -d "$R/etc/droiddeck/empty" ] && [ -d "$R/dev/dri" ]; then
  mountpoint -q "$R/dev/dri" 2>/dev/null || mount -o bind "$R/etc/droiddeck/empty" "$R/dev/dri" 2>/dev/null
fi

# ---- 网络 ----
echo 'nameserver 223.5.5.5' > "$R/etc/resolv.conf" 2>/dev/null

# ---- 环境 ----
ENVV=""
if [ -f "$ENVF" ]; then
  while IFS= read -r line; do
    [ -n "$line" ] && ENVV="$ENVV $line"
  done < "$ENVF"
fi

# ---- 进入 ----
echo $$ > "$R/run/droiddeck-guest.pid" 2>/dev/null
if [ "${1:-}" = "--raw" ]; then
  shift
  exec chroot "$R" "$@"
fi
exec chroot "$R" /usr/bin/env -i $ENVV "$@"
