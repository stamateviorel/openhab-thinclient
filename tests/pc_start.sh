#!/bin/bash
# Runs the unpacked image as a "PC" inside a throwaway container: real agent, session and SSH, a virtual screen, and
# FreeRDP's own server as the Windows PC (user jan, password geheim1). No kernel start: that needs a real PC or boot_test.sh.
#   docker run -d --rm --name nn-tc-pc --network nn-tc-net --cap-add SYS_ADMIN --security-opt apparmor=unconfined \
#     -v <folder with root/ = the unpacked image>:/w -v <this folder>:/t:ro [-v <freerdp.sh's packages>:/debs:ro] debian:trixie-slim bash /t/pc_start.sh <openHAB url> <mac>
R=/w/root; url=$1 mac=$2
mount --rbind /dev $R/dev; mount -t proc proc $R/proc; mount -t sysfs sysfs $R/sys; mount -t tmpfs -o mode=755 tmpfs $R/run; mount -t tmpfs tmpfs $R/tmp; chmod 1777 $R/tmp
cat /etc/resolv.conf > $R/run/resolv; mkdir -p $R/run/systemd/resolve; cp $R/run/resolv $R/run/systemd/resolve/stub-resolv.conf
if [ ! -x $R/usr/bin/Xvfb ]; then mkdir -p $R/debs; cp /debs/*.deb $R/debs/ 2>/dev/null && own=$(cd $R && ls debs/{freerdp-shadow-x11,freerdp3-shadow-x11,libfreerdp-shadow,libfreerdp-server3,libwinpr-tools,winpr-utils,winpr3-utils}*.deb 2>/dev/null | sed 's|^|/|' | tr '\n' ' ')
  chroot $R env own="${own:-freerdp3-shadow-x11 winpr3-utils}" sh -c 'apt-get -qq update; apt-get -qq install -y --no-install-recommends xvfb xdotool imagemagick $own' > /w/pc-apt.log 2>&1; fi
mkdir -p $R/run/thinclient/ask $R/run/sshd; chroot $R install -d -o thin -g thin /run/thinclient/session
rm -f $R/run/thinclient/ssh_host*; chroot $R ssh-keygen -q -t ecdsa -b 256 -N "" -C "" -f /run/thinclient/ssh_host_ecdsa_key
until token=$(chroot $R wget -qO- "$url/thinclient-boot/boot.ipxe?mac=${mac//:/-}&model=Container&serial=1&n=0" | grep -o 'nn.token=[^ ]*'); do sleep 1; done
echo "boot=live nn.server=$url/thinclient-boot nn.mac=$mac $token quiet" > /cmdline; mount --bind /cmdline $R/proc/cmdline
chroot $R /usr/sbin/sshd -E /tmp/sshd.log
chroot $R python3 -I /usr/lib/thinclient/agent > /w/pc-agent.log 2>&1 &
# the "Windows PC": its own screen :5
chroot $R Xvfb :5 -noreset -screen 0 1024x700x24 > /dev/null 2>&1 &
until [ -S $R/tmp/.X11-unix/X5 ]; do sleep 0.2; done; sleep 1
chroot $R sh -c 'DISPLAY=:5 xsetroot -solid "#0a64a4"; printf "jan:::%s:::\n" "$(winpr-hash3 -u jan -p geheim1 -f default 2>/dev/null | tail -1)" > /tmp/sam; chmod 644 /tmp/sam'
chroot $R sh -c 'winpr-hash3 -u jan -p geheim1 -f sam > /tmp/sam 2>/dev/null; HOME=/tmp DISPLAY=:5 freerdp-shadow-cli3 /port:3390 /sec:nla /sam-file:/tmp/sam /log-level:WARN' > /w/pc-rdp.log 2>&1 &
chroot $R Xvfb :0 -noreset -screen 0 1280x800x24 > /dev/null 2>&1 &
until [ -S $R/tmp/.X11-unix/X0 ]; do sleep 0.2; done; sleep 1
while :; do chroot --userspec=thin:thin --groups=audio,video $R env HOME=/home/thin DISPLAY=:0 python3 -I /usr/lib/thinclient/session >> /w/pc-session.log 2>&1; sleep 2; done
