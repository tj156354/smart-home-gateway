#!/bin/bash
# J3160(Braswell) 静默死机缓解：关 turbo 削电流阶跃 + 禁深 C-state（C6N/C6S/C7/C7S）
# 绕开 Atom 平台深睡眠冻结坑。只写 sysfs，完全可逆（reboot 后由 cpu-calm.service 重新施加）。
set -u
if [ -w /sys/devices/system/cpu/intel_pstate/no_turbo ]; then
  echo 1 > /sys/devices/system/cpu/intel_pstate/no_turbo
  echo "no_turbo=$(cat /sys/devices/system/cpu/intel_pstate/no_turbo)"
fi
N=0
for f in /sys/devices/system/cpu/cpu*/cpuidle/state*/disable; do
  s=$(dirname "$f")
  case "$(cat "$s/name")" in
    POLL|C1) ;;
    *) echo 1 > "$f" && N=$((N+1)) ;;
  esac
done
echo "deep_cstates_disabled=$N"
echo "cpu0_max_freq=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq 2>/dev/null)"