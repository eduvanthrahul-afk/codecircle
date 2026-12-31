package dev.codecircle.judge;

import java.util.Optional;

/** How to compile and run each supported language inside its container image. */
public enum Language {

    /** Built from judge-worker/cpp: gcc:14 plus a precompiled bits/stdc++.h for exactly these flags. */
    CPP("cpp", "codecircle-judge-cpp:14", "main.cpp", "g++ -O2 -std=c++17 -pipe -o main main.cpp", "./main", 2),
    JAVA("java", "eclipse-temurin:21-jdk", "Main.java", "javac -J-Xmx192m Main.java",
            "java -Xmx192m -Xss64m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 Main", 4),
    PYTHON("python", "python:3.13-slim", "main.py", null, "python3 main.py", 4);

    public final String id;
    public final String image;
    public final String fileName;
    /** null when there's nothing to compile */
    public final String compile;
    public final String run;
    /** CPU-time-ish limit for the program itself, in seconds (wall clock inside the container). */
    public final int timeLimitSeconds;

    Language(String id, String image, String fileName, String compile, String run, int timeLimitSeconds) {
        this.id = id;
        this.image = image;
        this.fileName = fileName;
        this.compile = compile;
        this.run = run;
        this.timeLimitSeconds = timeLimitSeconds;
    }

    public static Optional<Language> of(String id) {
        for (Language l : values()) {
            if (l.id.equals(id)) return Optional.of(l);
        }
        return Optional.empty();
    }
}
