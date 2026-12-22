#!/bin/sh
# Only run inside the session's bwrap namespace.
set -eu
# The supervisor verifies the effective cgroup before allowing the compiler to read source.
IFS= read -r gate
[ "$gate" = GO ] || exit 1
fail() {
    printf 'COMPILE_ERROR\n'
    exec /bin/cat /work/build.log
}
case "$1" in
    JAVA)
        # Short-lived VMs share one CPU. Use one C1 compiler thread per VM
        # to leave room for JDWP and JDI within the 48-task cgroup.
        /jdk/bin/javac -J-Xmx96m -J-XX:ActiveProcessorCount=1 -J-XX:TieredStopAtLevel=1 \
            -J-XX:CICompilerCount=1 -proc:none -g \
            -Xlint:-options --release 7 -encoding UTF-8 -d /work /inputs/solution.java >build.log 2>&1 || fail
        if [ ! -f /work/solution.class ]; then
            printf 'Declara la clase solution sin package.\n' >>build.log
            fail
        fi
        exec /jdk/bin/java -Dfile.encoding=UTF-8 -Xmx96m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 \
            -XX:TieredStopAtLevel=1 -XX:CICompilerCount=1 -cp /adapter /adapter/Debug.java
        ;;
    C)
        /usr/bin/gcc -g -O0 -std=c17 /inputs/solution.c -o /work/program -lm >build.log 2>&1 || fail
        ;;
    CPP)
        /usr/bin/g++ -g -O0 -std=c++11 /inputs/solution.cpp -o /work/program >build.log 2>&1 || fail
        ;;
    *) exit 2 ;;
esac
exec /usr/bin/gdb -q -nx -batch -iex 'set auto-load off' -iex 'set debuginfod enabled off' \
    -iex 'set may-call-functions off' -iex 'set disable-randomization off' \
    -x /adapter/debug_gdb.py --args /work/program
