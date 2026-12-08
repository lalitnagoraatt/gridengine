#!/bin/sh
#
# rocky9_java_deps.sh - set up the 3rd party Java build dependencies of Grid
# Engine on Rocky Linux 9 (JDK 21) and write build_private.properties.
#
# The original build expected these under /tools/PKG. They are taken from
# Maven Central (checked against the published SHA-1) and from the Rocky
# Linux packages ant and junit.
#
#   usage: scripts/rocky9_java_deps.sh [<deps_dir>]     (default: ~/sge-deps)
#
# Needs: curl, unzip, sha1sum, and "dnf install ant ant-junit junit".

set -e
DEPS=${1:-$HOME/sge-deps}
SRC=`cd \`dirname $0\`/..; pwd`
M=https://repo1.maven.org/maven2

fetch() {   # <maven path> <target file>
   if [ ! -f "$2" ]; then
      curl -sfL --max-time 300 -o "$2" "$M/$1"
      sum=`curl -sfL --max-time 60 "$M/$1.sha1" | cut -c1-40`
      echo "$sum  $2" | sha1sum -c - >/dev/null || { echo "checksum mismatch: $2"; rm -f "$2"; exit 1; }
   fi
   echo "ok  $2"
}

mkdir -p $DEPS/izpack-4.1.1/lib $DEPS/izpack-4.1.1/_build \
         $DEPS/izpack-4.1.1/bin/panels/UserInputPanel \
         $DEPS/swing-layout-1.0.3/lib $DEPS/junit-4.8.2/lib \
         $DEPS/apache-ant-1.8.2/lib $DEPS/javacc-5.0/bin/lib

fetch org/codehaus/izpack/izpack-standalone-compiler/4.1.1/izpack-standalone-compiler-4.1.1.jar \
      $DEPS/izpack-4.1.1/lib/standalone-compiler.jar
fetch net/java/dev/javacc/javacc/5.0/javacc-5.0.jar $DEPS/javacc-5.0/bin/lib/javacc.jar
fetch org/swinglabs/swing-layout/1.0.3/swing-layout-1.0.3.jar \
      $DEPS/swing-layout-1.0.3/lib/swing-layout-1.0.3.jar

# IzPack 4.1.1 "home": the build needs the compiled IzPack classes in
# _build and the UserInputPanel classes in bin/panels/UserInputPanel.
# The standalone compiler jar contains all of them.
TMP=`mktemp -d`
( cd $TMP && unzip -qo $DEPS/izpack-4.1.1/lib/standalone-compiler.jar 'lib/installer.jar' 'bin/panels/*' )
( cd $DEPS/izpack-4.1.1/_build && \
  unzip -qo ../lib/standalone-compiler.jar 'com/*' 'net/*' 'org/apache/regexp/*' && \
  unzip -qo $TMP/lib/installer.jar -x 'META-INF/*' && \
  for j in $TMP/bin/panels/*.jar; do unzip -qo $j -x 'META-INF/*'; done )
( cd $DEPS/izpack-4.1.1/bin/panels/UserInputPanel && \
  unzip -qo $TMP/bin/panels/UserInputPanel.jar -x 'META-INF/*' )
rm -rf $TMP

ln -sf /usr/share/java/junit.jar $DEPS/junit-4.8.2/lib/junit-4.8.2.jar
ln -sf /usr/share/java/ant.jar   $DEPS/apache-ant-1.8.2/lib/ant.jar

cat > $SRC/build_private.properties <<EOF
# Site-local Java build settings for the Rocky Linux 9 build host.
# (git-ignored; created by scripts/rocky9_java_deps.sh)
jgdi_libs.dir=$DEPS
javacc.home=$DEPS/javacc-5.0
libs.junit.classpath=$DEPS/junit-4.8.2/lib/junit-4.8.2.jar
izpack.home=$DEPS/izpack-4.1.1
hadoop.home=$DEPS/hadoop-0.20.203.0
EOF
echo "wrote $SRC/build_private.properties"
