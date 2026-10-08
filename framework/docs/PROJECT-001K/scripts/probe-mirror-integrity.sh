#!/usr/bin/env bash
A=https://maven.aliyun.com/repository/google
H=https://repo.huaweicloud.com/repository/maven
T=https://mirrors.cloud.tencent.com/nexus/repository/maven-public
P=( "androidx/core/core/1.13.0/core-1.13.0.aar"
    "androidx/appcompat/appcompat/1.6.1/appcompat-1.6.1.aar"
    "com/android/tools/build/aapt2/9.3.1-15703166/aapt2-9.3.1-15703166-linux.jar"
    "androidx/activity/activity-compose/1.9.0/activity-compose-1.9.0.aar" )
echo "=== 三家镜像字节一致性（sha256 前 16 位）==="
for p in "${P[@]}"; do
  ah=$(timeout 40 curl -s "$A/$p" | sha256sum | cut -c1-16)
  hh=$(timeout 40 curl -s "$H/$p" | sha256sum | cut -c1-16)
  th=$(timeout 60 curl -s "$T/$p" | sha256sum | cut -c1-16)
  if [ "$ah" = "$hh" ] && [ "$ah" = "$th" ]; then v="一致"; else v="不一致 <<<"; fi
  printf "  %-46s %s %s %s  %s\n" "${p##*/}" "$ah" "$hh" "$th" "$v"
done
echo
echo "=== 校验和文件可得性（阿里云 / 华为云）==="
for p in "androidx/core/core/1.13.0/core-1.13.0.aar.sha1" "androidx/core/core/1.13.0/core-1.13.0.aar.sha512" "androidx/core/core/1.13.0/core-1.13.0.aar.md5"; do
  ca=$(timeout 20 curl -s -o /dev/null -w "%{http_code}" -I "$A/$p")
  ch=$(timeout 20 curl -s -o /dev/null -w "%{http_code}" -I "$H/$p")
  printf "  %-40s aliyun=%s huawei=%s\n" "${p##*/}" "$ca" "$ch"
done
