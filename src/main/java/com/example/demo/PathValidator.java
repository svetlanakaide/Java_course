package com.example.demo;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;

public class PathValidator {
    public static Path resolveSafe(Path baseDir, String relativeFile) {
        if (baseDir == null || relativeFile == null || relativeFile.isBlank()) {
            return null;
        }
        try {
            Path normalizedBase = baseDir.normalize();
            Path result = normalizedBase.resolve(relativeFile).normalize();
            return result.startsWith(normalizedBase) ? result : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    public static void main(String[] args) {
        Path base = Path.of("workspace", "reports").toAbsolutePath().normalize();
        System.out.println(resolveSafe(base, "2026/q1.txt"));
        System.out.println(resolveSafe(base, "../../etc/passwd"));
    }
}