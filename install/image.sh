# Used by install.sh and update.sh, with $here (the copied package) set: the Linux of the thin clients in a folder of its own.
# Not in openHAB's data folder (/var/lib/openhab): its back-ups would take these 600 MB along every time.
images=/var/lib/openhab-thinclient/image
was=/var/lib/openhab/thinclient/image   # where the first version kept it
files="vmlinuz initrd.img shimx64.efi root.squashfs version"

image_fits() {
  local need free; need=$(du -sm "$here/image" | cut -f1); free=$(df -Pm /var/lib | awk 'NR==2{print $4}')
  [ "$free" -gt $((need + 500)) ] || { echo "STOP: not enough space: $free MB free, $((need + 500)) MB needed"; exit 1; }
}
image_place() {  # first everything next to it, then the change in one go; version last: only a complete image counts
  local f; install -d -m 755 "${images%/*}" "$images"
  for f in $files; do install -m 644 "$here/image/$f" "$images/.$f.new"; done
  for f in $files; do mv -f "$images/.$f.new" "$images/$f"; done
}
image_tidy() {  # only when the new one is there, and only our own files
  local f; [ -s "$images/version" ] && [ -d "$was" ] || return 0
  for f in $files; do rm -f "$was/$f" "$was/.$f.new"; done; rmdir "$was" 2>/dev/null || true
}
