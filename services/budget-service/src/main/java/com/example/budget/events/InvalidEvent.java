package com.example.budget.events;

public class InvalidEvent extends RuntimeException {
    public InvalidEvent(String message) {
        super(message);
    }
}
