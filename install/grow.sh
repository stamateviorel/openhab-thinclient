#!/usr/bin/env bash
# Lets Linux use a disk that was made bigger, while it runs. The system partition grows to the end of the disk. A swap
# partition behind it is replaced by a swap file. Anything else behind it: stops, nothing changed.
#   sudo bash grow.sh
set -euo pipefail
mnt=${TEST_MNT:-/} etc=${TEST_ETC:-/etc}
stop() { echo "STOP: $*. Nothing was changed; paste this:"; lsblk -o NAME,SIZE,FSTYPE,MOUNTPOINTS "$disk" 2>/dev/null || true; exit 1; }
[ "$(id -u)" = 0 ] || { echo "run this with sudo"; exit 1; }
root=$(findmnt -no SOURCE "$mnt"); disk=${TEST_DISK:-/dev/$(lsblk -no PKNAME "$root" | head -1)}
[ "$(lsblk -dno TYPE "$root")" = part ] || stop "the system is not directly on a partition"
[ "$(findmnt -no FSTYPE "$mnt")" = ext4 ] || stop "the system is not on ext4"
nr=$(cat /sys/class/block/"${root##*/}"/partition); start=$(cat /sys/class/block/"${root##*/}"/start)
free=$(( ($(blockdev --getsz "$disk") - start - $(cat /sys/class/block/"${root##*/}"/size)) / 2097152 ))
[ "$free" -ge 5 ] || stop "there is no new space on $disk ($free GB behind the system)"
behind=() swaps=()
for p in $(lsblk -nro NAME "$disk" | tail -n +2); do
  [ "/dev/$p" != "$root" ] && [ "$(cat /sys/class/block/"$p"/start)" -gt "$start" ] || continue
  kind=$(blkid -p -o value -s TYPE "/dev/$p" 2>/dev/null || true); code=$(blkid -p -o value -s PART_ENTRY_TYPE "/dev/$p" 2>/dev/null || true)
  case "$kind:$code" in swap:*) swaps+=("/dev/$p");; *:0x5|*:0xf|*:0x85) ;; *) stop "/dev/$p is behind the system and is not swap ($kind $code)";; esac
  behind+=("$(cat /sys/class/block/"$p"/partition)")
done
keep=$etc/../root/partitions-before-$(date +%Y%m%d-%H%M%S).txt; mkdir -p "$(dirname "$keep")"; sfdisk -d "$disk" > "$keep"; echo "The old layout is kept in $(realpath "$keep")"
size=0
for s in "${swaps[@]}"; do
  size=$((size + $(blockdev --getsize64 "$s") / 1048576)); if swapon --show=NAME --noheadings | grep -qx "$s"; then swapoff "$s"; fi
done
for n in $(printf '%s\n' "${behind[@]}" | sort -rn); do sfdisk -q --no-reread --force --delete "$disk" "$n" 2>/dev/null; partx -d --nr "$n" "$disk"; done
[ "$(sfdisk -d "$disk" | sed -n 's/^label: //p')" = gpt ] && sfdisk -q --no-reread --force --relocate gpt-bak-std "$disk" 2>/dev/null
echo ', +' | sfdisk -q --no-reread --force -N "$nr" "$disk" 2>/dev/null
partx -u --nr "$nr" "$disk"
resize2fs "$root" 2>&1 | tail -1
if [ ${#swaps[@]} -gt 0 ]; then
  [ $size -ge 2048 ] || size=2048
  file=${mnt%/}/swapfile; fallocate -l "${size}M" "$file"; chmod 600 "$file"; mkswap -q "$file" >/dev/null; [ -n "${TEST_MNT:-}" ] || swapon "$file"
  sed -i -E 's/^([^#[:space:]]+[[:space:]]+(none|swap)[[:space:]]+swap[[:space:]].*)$/# replaced by the swap file: \1/' "$etc/fstab"; echo '/swapfile none swap sw 0 0' >> "$etc/fstab"
  if [ -d "$etc/initramfs-tools" ]; then mkdir -p "$etc/initramfs-tools/conf.d"; echo 'RESUME=none' > "$etc/initramfs-tools/conf.d/resume"; [ -n "${TEST_MNT:-}" ] || update-initramfs -u; fi  # else every start waits for the old swap
fi
echo "RESULT: the system now has"; df -h "$mnt"
