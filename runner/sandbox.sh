#!/bin/sh
# Solo lo ejecuta Bubblewrap, con estos archivos y sin acceso al proyecto.
set -eu
compilation_error() {
    printf 'COMPILATION_ERROR\n'
    exec /bin/cat /work/compilacion.log >&2
}

case "$1" in
    JAVA)
        if [ "${RETOLAB_JAVA7:-}" = "1" ]; then
            # JDK 7 real: sin --release (no existe) ni opciones de JVM posteriores a 7.
            /jdk7/bin/javac -J-Xmx128m -Xlint:-options \
                -source 7 -target 7 -encoding UTF-8 -proc:none -d /work /inputs/solution.java \
                > /work/compilacion.log 2>&1 || compilation_error
            if [ ! -f /work/solution.class ]; then
                printf 'COMPILATION_ERROR\n'
                printf 'Declara la clase solution sin package en solution.java.\n' >&2
                exit 0
            fi
            set -- /jdk7/bin/java -Xmx128m -XX:+UseSerialGC \
                -Dfile.encoding=UTF-8 -Duser.language=en -Duser.country=US -Djava.io.tmpdir=/tmp \
                -cp /work solution
        else
            /jdk/bin/javac -J-Xmx128m -J-XX:ActiveProcessorCount=1 -Xlint:-options \
                --release 7 -encoding UTF-8 -proc:none -d /work /inputs/solution.java \
                > /work/compilacion.log 2>&1 || compilation_error
            if [ ! -f /work/solution.class ]; then
                printf 'COMPILATION_ERROR\n'
                printf 'Declara la clase solution sin package en solution.java.\n' >&2
                exit 0
            fi
            set -- /jdk/bin/java -Xmx128m -XX:+UseSerialGC -XX:ActiveProcessorCount=1 \
                -Dfile.encoding=UTF-8 -Duser.language=en -Duser.country=US -Djava.io.tmpdir=/tmp \
                -cp /work solution
        fi
        ;;
    C)
        /usr/bin/gcc -std=c17 -O2 /inputs/solution.c -o /work/solution -lm \
            > /work/compilacion.log 2>&1 || compilation_error
        set -- /work/solution
        ;;
    CPP)
        /usr/bin/g++ -std=c++11 -O2 /inputs/solution.cpp -o /work/solution \
            > /work/compilacion.log 2>&1 || compilation_error
        set -- /work/solution
        ;;
    *) exit 2 ;;
esac
printf 'RUNNING\n'
exec "$@" < /inputs/stdin
