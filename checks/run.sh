#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -source 8 -target 8 -Xlint:-options -encoding UTF-8 -d "$tmp" app/src/main/java/ru/lumatext/app/Book.java checks/BookChecks.java
java -Xmx32m -cp "$tmp" ru.lumatext.app.BookChecks "$tmp"
