package com.example.notification.events;

public class InvalidEvent extends RuntimeException {
    public InvalidEvent(String message) {
        super(message);
    }
}
