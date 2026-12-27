#!/bin/sh
set -eu

evidence_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
run_dir=$(mktemp -d "${TMPDIR:-/tmp}/dumpythread-contention.XXXXXX")
printf 'Demo artifacts will be written to %s\n' "$run_dir"

mkdir -p "$run_dir/before/classes" "$run_dir/after/classes"
cp "$evidence_dir/ContentionDemo.java" "$evidence_dir/SampleWorker.java" "$run_dir/before/"
cp "$evidence_dir/ContentionDemo.java" "$evidence_dir/SampleWorker.java" "$run_dir/after/"

javac -d "$run_dir/before/classes" "$run_dir/before/"*.java
if java -cp "$run_dir/before/classes" example.ContentionDemo > "$run_dir/before/test.txt" 2>&1; then
    echo 'The baseline unexpectedly passed.' >&2
    exit 1
fi
cat "$run_dir/before/test.txt"
grep -q 'AssertionError: Independent work was blocked during the slow operation' "$run_dir/before/test.txt"
java -XX:+StartAttachListener -cp "$run_dir/before/classes" example.ContentionDemo capture "$run_dir/before"

patch -d "$run_dir/after" -p1 < "$evidence_dir/fix.patch"
javac -d "$run_dir/after/classes" "$run_dir/after/"*.java
java -cp "$run_dir/after/classes" example.ContentionDemo > "$run_dir/after/test.txt"
cat "$run_dir/after/test.txt"
java -XX:+StartAttachListener -cp "$run_dir/after/classes" example.ContentionDemo capture "$run_dir/after"

for index in 1 2; do
    grep -A 2 '^"demo-waiter"' "$run_dir/before/dump-$index.txt" | grep -q 'State: BLOCKED'
    grep -A 8 '^"demo-lock-owner"' "$run_dir/before/dump-$index.txt" | grep -q -- '- locked <'
    grep -A 2 '^"demo-lock-owner"' "$run_dir/after/dump-$index.txt" | grep -q 'State: TIMED_WAITING'
    if grep -q '^"demo-waiter"' "$run_dir/after/dump-$index.txt"; then
        echo "The waiter was still present in fixed capture $index." >&2
        exit 1
    fi
done

printf 'Verified the before/after test and captured two dumps per version in %s\n' "$run_dir"
