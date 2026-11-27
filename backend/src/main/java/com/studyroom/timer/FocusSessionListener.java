package com.studyroom.timer;

/**
 * Notified once for every focus phase that finishes on the shared timer.
 *
 * <p>{@link TimerService} calls this only after its compare-and-set write has
 * succeeded, so exactly one request observes each completion even when many
 * clients poll the same expired timer at once.</p>
 */
@FunctionalInterface
public interface FocusSessionListener {

    FocusSessionListener NONE = (roomCode, focus) -> { };

    void focusCompleted(String roomCode, TimerState.FinishedFocus focus);
}
