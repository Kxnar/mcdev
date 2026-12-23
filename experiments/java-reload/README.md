# Java reload, an experiment

Not part of mcdev. It replaces the body of one loaded class in a running game, using a JVM agent.

```sh
cd your-project
/path/to/experiments/java-reload/reload.sh src/main/java/example/CrusherBlockEntity.java example.CrusherBlockEntity
```

It compiles that file into a temporary directory, so Gradle's output stays as it was, and swaps the class between two server ticks. It answers `restart required` and changes nothing if

- the file does not compile, or holds more than the one class. Nested classes count
- the class is not loaded, or its fields, methods or supertypes changed
- Fabric or a mixin changes the class while loading it

Static values and existing objects keep their state, and code that already ran is not run again. When in doubt, restart. It needs `mcdev` on PATH and Linux.
