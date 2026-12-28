#!/usr/bin/env bash
# Сборка и запуск: ./run.sh            — веб-интерфейс http://localhost:8080
#                 ./run.sh --cli=quick-demo  — эксперимент из командной строки
#                 ./run.sh --cli=winter-base --repeats=10  — серия повторений со статистикой
set -e
cd "$(dirname "$0")"
if [ ! -f target/adaptive-home-1.0.0.jar ]; then
  mvn -q -B -DskipTests package
fi
exec java --enable-native-access=ALL-UNNAMED -Dstdout.encoding=UTF-8 -jar target/adaptive-home-1.0.0.jar "$@"
