#!/usr/bin/env bash
# TU-07e2 — one-time setup of the terminal slot pool (run as root on the terminal host, e.g. Ubuntu 24.04 in WSL2).
#
# Creates a dedicated XFS filesystem (loop file) with project quotas, so that every slot has a hard block and inode
# limit that the rootless terminal service cannot change, and that only the pool uses (L4). Each slot NN gets
#   NN/home     owned by the container user (uid 1000 inside the service account's user namespace), read-write mount
#   NN/uploads  owned by the service account, mounted read-only into the container
# The service verifies the quotas at every start (statfs of each slot's home) and refuses to start otherwise.
#
# Usage: setup-slots.sh <service-user> [slots] [quota-bytes] [inodes]
#   defaults: 16 slots, 2 GiB, 200000 inodes. Paths: /var/lib/keplura-terminal/{pool.xfs,slots,state}
set -euo pipefail

user="${1:?service account required}"
slots="${2:-16}"
quota="${3:-2147483648}"
inodes="${4:-200000}"
base=/var/lib/keplura-terminal
pool="$base/pool.xfs"
mountpoint="$base/slots"

[[ "$(id -u)" == 0 ]] || { echo "run as root" >&2; exit 2; }
command -v mkfs.xfs >/dev/null || { echo "xfsprogs required (apt-get install xfsprogs)" >&2; exit 2; }
id "$user" >/dev/null
[[ "$slots" =~ ^[0-9]+$ && "$quota" =~ ^[0-9]+$ && "$inodes" =~ ^[0-9]+$ ]] || { echo "invalid numbers" >&2; exit 2; }

install -d -m 0755 "$base"
if ! mountpoint -q "$mountpoint"; then
  if [[ ! -f "$pool" ]]; then
    # Pool size: all slot quotas plus 10 % filesystem overhead. Sparse; space is used only as slots fill.
    truncate -s $(( slots * quota + slots * quota / 10 + 512 * 1024 * 1024 )) "$pool"
    mkfs.xfs -q "$pool"
  fi
  install -d -m 0755 "$mountpoint"
  mount -o loop,prjquota,nodev,nosuid "$pool" "$mountpoint"
  echo "Add to /etc/fstab for reboots:  $pool $mountpoint xfs loop,prjquota,nodev,nosuid 0 0"
fi

for (( i = 0; i < slots; i++ )); do
  n=$(printf '%02d' "$i")
  dir="$mountpoint/$n"
  install -d -m 0755 -o "$user" -g "$user" "$dir" "$dir/uploads"
  install -d -m 0700 -o "$user" -g "$user" "$dir/home"
  project=$(( 7000 + i ))
  xfs_quota -x -c "project -s -p $dir $project" "$mountpoint" >/dev/null
  xfs_quota -x -c "limit -p bhard=$quota ihard=$inodes $project" "$mountpoint"
done
chown "$user:$user" "$mountpoint"

install -d -m 0700 -o "$user" -g "$user" "$base/state"
install -d -m 0750 -o "$user" -g "$user" /run/keplura-terminal
install -d -m 0750 -o root -g "$user" /etc/keplura-terminal

# The home directories belong to the container user inside the service account's user namespace.
for (( i = 0; i < slots; i++ )); do
  n=$(printf '%02d' "$i")
  runuser -u "$user" -- sh -c "cd /tmp && podman unshare chown 1000:1000 '$mountpoint/$n/home' && podman unshare chmod 0700 '$mountpoint/$n/home'"
done

echo "Slots ready: $slots x $quota bytes, $inodes inodes, below $mountpoint"
