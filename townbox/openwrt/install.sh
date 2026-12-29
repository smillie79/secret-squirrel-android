#!/bin/sh
# Run on the router, from the folder this was copied to:   sh install.sh "Aurukun"
set -e
cd "$(dirname "$0")"
[ -n "$1" ] || { echo 'Give the town a name:  sh install.sh "Aurukun"'; exit 1; }
[ -f /etc/openwrt_release ] || { echo "This is for OpenWrt routers. See README.md for others."; exit 1; }
. /etc/openwrt_release
case "$DISTRIB_ARCH" in
	aarch64*) chip=arm64 ;;
	arm_cortex-a*) chip=armv7 ;;
	mipsel*) chip=mipsle ;;
	mips_*) chip=mips ;;
	x86_64) chip=amd64 ;;
	*) echo "No build here for $DISTRIB_ARCH"; exit 1 ;;
esac
[ -f "townbox-$chip" ] || { echo "townbox-$chip is missing from this folder"; exit 1; }
[ -x /etc/init.d/townbox ] && /etc/init.d/townbox stop || true
cp "townbox-$chip" /usr/bin/townbox
chmod 755 /usr/bin/townbox
cp townbox.init /etc/init.d/townbox
chmod 755 /etc/init.d/townbox
[ -f /etc/config/townbox ] || cp townbox.config /etc/config/townbox
uci set townbox.main.name="$1"
uci commit townbox
# Survives a firmware update.
grep -qx /etc/townbox/ /etc/sysupgrade.conf || echo /etc/townbox/ >> /etc/sysupgrade.conf
/etc/init.d/townbox enable
/etc/init.d/townbox start
sleep 2
/etc/init.d/townbox join
echo "Scan that with Secret Squirrel, or print /etc/townbox/join.png and put it on the wall."
