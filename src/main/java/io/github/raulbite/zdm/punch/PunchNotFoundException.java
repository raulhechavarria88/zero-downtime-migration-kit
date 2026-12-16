package io.github.raulbite.zdm.punch;

public class PunchNotFoundException extends RuntimeException {
    public PunchNotFoundException(long id) {
        super("punch " + id + " does not exist");
    }
}
