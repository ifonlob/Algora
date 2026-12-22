#!/bin/bash
# Provision only a disposable hosted runner. Never install packages on a developer host.
set -euo pipefail
[[ ${RUNNER_ENVIRONMENT:-} == github-hosted && $RUNNER_OS == Linux && $RUNNER_ARCH == X64 ]]
case "$1" in
    debian) image= ;;
    fedora)
        image=https://download.fedoraproject.org/pub/fedora/linux/releases/44/Cloud/x86_64/images/Fedora-Cloud-Base-Generic-44-1.7.x86_64.qcow2
        digest=28680fe5b371a5a82ebf43a31926e086a168e59949d03969c5093e7071f90b7f ;;
    arch)
        image=https://geo.mirror.pkgbuild.com/images/v20261215.640028/Arch-Linux-x86_64-cloudimg-20261215.640028.qcow2
        digest=3de1de012f79d1a1f7b06be245563f37074f02502361016419e3dcb35e64cb29 ;;
    *) exit 2 ;;
esac
test -c /dev/kvm
sources=(-o Dir::Etc::sourcelist=/etc/apt/sources.list.d/ubuntu.sources -o Dir::Etc::sourceparts=-)
sudo apt-get "${sources[@]}" update -qq
sudo apt-get "${sources[@]}" install -y --no-install-recommends qemu-system-x86 ovmf qemu-utils acl
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
export LIMA_HOME="$RUNNER_TEMP/lima"
curl -fsSL https://github.com/lima-vm/lima/releases/download/v2.3.1/lima-2.3.1-Linux-x86_64.tar.gz -o lima.tgz
echo '7689effbf7725295236084c620d8f6c53e3a5a8d262f14c92fd2e19459e51f13  lima.tgz' | sha256sum -c -
tar -xzf lima.tgz -C "$RUNNER_TEMP"
lima="$RUNNER_TEMP/bin/limactl"
if [[ -n $image ]]; then
    printf 'images:\n- location: "%s"\n  arch: x86_64\n  digest: sha256:%s\n' "$image" "$digest" > host.yaml
    sed -n '/^cpus:/,$p' scripts/portable/debian.yaml >> host.yaml
else
    cp scripts/portable/debian.yaml host.yaml
fi
"$lima" start --name=cert --tty=false --mount-none host.yaml
guest() { "$lima" shell --workdir / cert "$@"; }
guest bash -ec 'cat /etc/os-release; uname -a; systemd-detect-virt; test "$(uname -m)" = x86_64'
if [[ $1 != debian ]]; then
    guest bash -ec 'if [[ ! -c /dev/kvm ]]; then echo "BLOCKED: no nested KVM for the portable ZIP"; exit 78; fi'
fi
curl -fsSL https://github.com/ifonlob/Algora/releases/download/v1.0.0/algora-1.0.0.tar.gz -o old.tar.gz
echo '51e23c5ce3db90a148184a649792a92dc996b98179acc1ad71661968a9d21dc9  old.tar.gz' | sha256sum -c -
echo "64541104846ad56ed07b8cf231cc4f78d0935e16393c0fafdef96a899723e48c  entrega/candidatos/algora-1.1.0-rc.72-linux-x86_64.zip" | sha256sum -c -
tar -cf - scripts/ci frontend/{package.json,package-lock.json,playwright.config.ts,tests} old.tar.gz entrega origen |
    guest bash -ec 'mkdir ~/cert; cd ~/cert; tar -xf -'
guest bash -ec '
    cd ~/cert
    case "$1" in
    debian)
        sudo apt-get update -qq
        sudo env DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
            docker.io docker-cli docker-compose acl nodejs npm unzip gdb build-essential openjdk-21-jre-headless bubblewrap dbus-user-session
        sudo systemctl start docker
        sudo setfacl -m "u:$(id -un):rw" /var/run/docker.sock
        dpkg-query -W docker.io docker-compose gcc g++ gdb bubblewrap nodejs
        curl -fsSL https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.21.1%2B2/OpenJDK17U-jdk_x64_linux_hotspot_17.0.21.1_2.tar.gz -o jdk.tgz
        echo "0b0ac5eab6db6abaec68c9913bcddb31321e5da411c45073d520d9c125e6f7b4  jdk.tgz" | sha256sum -c -
        sudo mkdir /usr/lib/jvm/java-17-openjdk-amd64
        sudo tar -xzf jdk.tgz --strip-components=1 -C /usr/lib/jvm/java-17-openjdk-amd64
        curl -fsSL https://github.com/clangd/clangd/releases/download/20.1.8/clangd-linux-20.1.8.zip -o clangd.zip
        echo "98493005e2c7532e69827987d909c46295e2ee997a48228606e7777547994490  clangd.zip" | sha256sum -c -
        unzip -q clangd.zip
        export RETOLAB_CLANGD_HOME="$PWD/clangd_20.1.8"
        unzip -p entrega/candidatos/*-linux-x86_64.zip algora.tar.gz > algora.tar.gz
        echo "426b09e12d3bf01c337c44f884e1b29cba9781f4c31a485de3969bc8a25b10ff  algora.tar.gz" > SHA256SUMS
        ;;
    fedora)
        sudo dnf install -y qemu-kvm edk2-ovmf nodejs npm acl nss atk cups-libs libXcomposite libXdamage libXrandr mesa-libgbm alsa-lib pango ;;
    arch)
        sudo pacman -Syu --noconfirm qemu-desktop edk2-ovmf nodejs npm acl nss atk cups libxcomposite libxdamage libxrandr mesa alsa-lib pango ;;
    esac
    npm --prefix frontend ci --no-fund --no-audit
    if [[ $1 == debian ]]; then
        (cd frontend && npx playwright install --with-deps chromium)
        python3 -u scripts/ci/native_x64.py algora.tar.gz old.tar.gz evidence
    else
        sudo setfacl -m "u:$(id -un):rw" /dev/kvm
        (cd frontend && npx playwright install chromium)
        python3 -u scripts/ci/candidate.py vm --disposable --upgrade-from origen/candidatos --legacy old.tar.gz --frozen --reports evidence
    fi
' cert "$1" || status=$?
mkdir evidence
guest bash -ec 'cd ~/cert/evidence; tar -cf - .' | tar -xf - -C evidence
exit "${status:-0}"
