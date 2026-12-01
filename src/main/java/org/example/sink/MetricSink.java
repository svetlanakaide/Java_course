package org.example.sink;

@FunctionalInterface
public interface MetricSink {
    void record(String operation, long elapsedNanos);
}