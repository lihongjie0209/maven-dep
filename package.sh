#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
case "$(uname -s)" in
  Linux*) platform=linux ;;
  Darwin*) platform=macos ;;
  MINGW*|MSYS*) platform=windows ;;
  *) exit 1 ;;
esac
mvn -B "$@" clean package
args=()
if [[ $platform == windows ]]; then
  args+=(--win-console)
  if [[ -f "$JAVA_HOME/bin/jvmcicompiler.dll" ]]; then
    args+=(--java-options "-XX:+UnlockExperimentalVMOptions -XX:-UseJVMCICompiler"
           --jlink-options "--strip-native-commands --strip-debug --no-man-pages --no-header-files --exclude-files=glob:**/jvmcicompiler.dll")
  fi
fi
# jdeps plus runtime providers used by TLS, non-UTF8 POMs and ZIP files.
modules=java.base,java.compiler,java.naming,java.net.http,java.security.jgss,java.sql,jdk.unsupported,jdk.crypto.ec,jdk.zipfs,jdk.charsets,java.management
jpackage --add-modules "$modules" --type app-image --name maven-dep --input target/app \
  --main-jar maven-dep-0.1.0.jar --dest target/dist "${args[@]}"
cd target/dist
name=maven-dep-0.1.0-$platform-$(uname -m)
case $platform in
  windows)
    ./maven-dep/maven-dep.exe --help
    powershell.exe -NoProfile -Command "Compress-Archive -Path maven-dep -DestinationPath $name.zip" ;;
  macos)
    ./maven-dep.app/Contents/MacOS/maven-dep --help
    tar czf "$name.tar.gz" maven-dep.app ;;
  linux)
    ./maven-dep/bin/maven-dep --help
    tar czf "$name.tar.gz" maven-dep ;;
esac

image=maven-dep
suffix=
if [[ $platform == macos ]]; then image=maven-dep.app; fi
if [[ $platform == windows ]]; then suffix=.exe; fi
mkdir -p ../launcher
cp ../../scripts/launcher.go ../launcher/
jar --create --file ../launcher/image.zip --no-manifest -C "$image" .
CGO_ENABLED=0 go build -trimpath -ldflags="-s -w" -o "$name$suffix" ../launcher/launcher.go
"./$name$suffix" --version
