#!/bin/bash

for f in $(find ./core/src/main ./server-bukkit/src/main -name '*.java'); do java -jar google-java-formatter.jar --aosp --fix-imports-only -r $f; done
