package org.example.event;

import org.example.event.DataEvent;
@FunctionalInterface
public interface DataServiceListener {
    void onDataChanged(DataEvent event);
}