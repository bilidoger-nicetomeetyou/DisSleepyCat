#!/usr/bin/env bash
# A: 国内 Maven 镜像覆盖率探测
M=( "aliyun|https://maven.aliyun.com/repository/google"
    "huawei|https://repo.huaweicloud.com/repository/maven"
    "tencent|https://mirrors.cloud.tencent.com/nexus/repository/maven-public"
    "netease|https://mirrors.163.com/maven" )
P=( "androidx/core/core/1.13.0/core-1.13.0.pom"
    "androidx/core/core/1.13.0/core-1.13.0.aar"
    "androidx/core/core/1.13.0/core-1.13.0.module"
    "androidx/activity/activity-compose/1.9.0/activity-compose-1.9.0.pom"
    "androidx/activity/activity-compose/1.9.0/activity-compose-1.9.0.aar"
    "androidx/appcompat/appcompat/1.6.1/appcompat-1.6.1.pom"
    "androidx/appcompat/appcompat/1.6.1/appcompat-1.6.1.aar"
    "androidx/lifecycle/lifecycle-runtime-ktx/2.8.7/lifecycle-runtime-ktx-2.8.7.pom"
    "androidx/lifecycle/lifecycle-runtime-ktx/2.8.7/lifecycle-runtime-ktx-2.8.7.aar"
    "androidx/compose/runtime/runtime-saveable/1.6.8/runtime-saveable-1.6.8.pom"
    "androidx/compose/ui/ui-tooling/1.6.8/ui-tooling-1.6.8.pom"
    "androidx/compose/ui/ui-tooling-preview/1.6.8/ui-tooling-preview-1.6.8.pom"
    "com/android/tools/build/aapt2/9.3.1-15703166/aapt2-9.3.1-15703166.pom"
    "com/android/tools/build/aapt2/9.3.1-15703166/aapt2-9.3.1-15703166-linux.jar" )
OUT=/tmp/opencode/mirror-probe.tsv; : > "$OUT"
printf "%-9s %-58s %5s %9s %8s\n" mirror artifact code bytes ms
for m in "${M[@]}"; do
  n="${m%%|*}"; b="${m#*|}"
  for p in "${P[@]}"; do
    r=$(timeout 25 curl -s -o /tmp/opencode/.blob -w "%{http_code} %{size_download} %{time_total}" "$b/$p" 2>/dev/null || echo "000 0 0")
    c=$(echo "$r"|awk '{print $1}'); s=$(echo "$r"|awk '{print $2}'); t=$(echo "$r"|awk '{printf "%.0f",$3*1000}')
    printf "%-9s %-58s %5s %9s %8s\n" "$n" "${p##*/}" "$c" "$s" "$t"
    printf "%s\t%s\t%s\t%s\t%s\n" "$n" "$p" "$c" "$s" "$t" >> "$OUT"
  done
done
echo "=== 汇总 ==="
for n in aliyun huawei tencent netease; do
  tot=$(awk -v n="$n" '$1==n' "$OUT" | wc -l)
  ok=$(awk -v n="$n" '$1==n && $3==200' "$OUT" | wc -l)
  avg=$(awk -v n="$n" '$1==n && $3==200 {s+=$5;c++} END{if(c)printf "%.0f",s/c; else print "-"}' "$OUT")
  printf "  %-9s %2d/%-2d 命中  平均 %sms\n" "$n" "$ok" "$tot" "$avg"
done
