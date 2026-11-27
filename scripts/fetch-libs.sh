#!/usr/bin/env bash
# Downloads the Google Play services Wearable libraries (and their AndroidX dependencies) from Google's Maven
# repository, checks each file's SHA-256, and unpacks them into libs/. They are not stored in this repository.
set -euo pipefail
R=$(cd "$(dirname "$0")/.." && pwd); L=$R/libs; M=https://dl.google.com/dl/android/maven2
mkdir -p "$L/dl" "$L/jars" "$L/x" "$L/compile"
# group/artifact/version/ext/sha256
while read -r g a v e sum; do
  [ -z "$g" ] && continue
  f=$L/dl/$a-$v.$e
  [ -f "$f" ] || curl -fsSL "$M/${g//.//}/$a/$v/$a-$v.$e" -o "$f"
  echo "$sum  $f" | sha256sum -c --quiet - || { echo "Checksum mismatch: $f" >&2; rm -f "$f"; exit 1; }
  if [ "$a" = wearable ]; then cp "$f" "$L/compile/wearable-$v.jar"; continue; fi   # compile-only (provided by the watch)
  if [ "$e" = aar ]; then
    rm -rf "$L/x/$a-$v"; mkdir -p "$L/x/$a-$v"; (cd "$L/x/$a-$v" && unzip -q -o "$f")
    cp "$L/x/$a-$v/classes.jar" "$L/jars/$a-$v.jar"
  else cp "$f" "$L/jars/$a-$v.jar"; fi
done <<'LIST'
androidx.annotation annotation 1.1.0 jar d38d63edb30f1467818d50aaf05f8a692dea8b31392a049bfa991b159ad5b692
androidx.collection collection 1.0.0 jar 9c8d117b5c2bc120a1cdfeb857e05b495b16c36013570372a708f7827e3ac9f9
androidx.core core 1.2.0 aar 524b8b88ceb6a74a7e44e6b567a135660f211799904cb218bfee5be1166820b2
androidx.arch.core core-common 2.0.0 jar 4b80b337779b526e64b0ee0ca9e0df43b808344d145f8e9b1c42a134dac57ad8
androidx.lifecycle lifecycle-common 2.0.0 jar 7bad7a188804adea6fa1f35d5ef99b705f20bd93ecadde484760ff86b535fefc
androidx.lifecycle lifecycle-runtime 2.0.0 aar e4afc9e636183f6f3e0edf1cf46121a492ffd2c673075bb07f55c7a99dd43cfb
androidx.versionedparcelable versionedparcelable 1.1.0 aar 9a1d77140ac222b7866b5054ee7d159bc1800987ed2d46dd6afdd145abb710c1
com.google.android.gms play-services-base 18.5.0 aar 59a5c0c2da12311d75d965ce1f419498536b1a167fb28ff7dfc2dfd9cefa4157
com.google.android.gms play-services-basement 18.4.0 aar ce5c936fd66814b3602f5c6a5e929911ff973d4b05f6de9996da596bef97cad2
com.google.android.gms play-services-tasks 18.2.0 aar 7f2aaa8f502068eaf54356ca92aec04271d6e7c416c52c45c0d23440fcbd1654
com.google.android.gms play-services-wearable 18.2.0 aar eca71bf8ef4139cbb59a0ef960c3edf68cf6bd508c3140a4f6a2288b993cb19e
com.google.android.wearable wearable 2.9.0 jar 44d16efa97da4088ba43fecf42dcea230735d693b0c534d7b1060b1fd36eac5e
LIST
echo "Libraries ready in $L"
