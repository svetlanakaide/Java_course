package org.example.sink;

@FunctionalInterface
public interface LogSink {
    void log(String message);
}