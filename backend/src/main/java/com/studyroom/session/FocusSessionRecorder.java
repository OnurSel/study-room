package com.studyroom.session;

import com.studyroom.presence.PresenceService;
import com.studyroom.task.Task;
import com.studyroom.task.TaskService;
import com.studyroom.timer.FocusSessionListener;
import com.studyroom.timer.TimerState;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Objects;

/**
 * Writes one {@code study_sessions} row to PostgreSQL for every focus phase the
 * shared timer finishes.
 *
 * <p>Live state stays in Redis; this is the bridge that turns a finished focus
 * phase into permanent history. Task and participant counts are read from
 * Redis at the moment the completion is observed:</p>
 * <ul>
 *   <li>completed tasks = tasks marked done whose last change falls inside the
 *       focus interval;</li>
 *   <li>participants = people present in the room at that moment.</li>
 * </ul>
 */
@Component
public class FocusSessionRecorder implements FocusSessionListener {

    private final SessionService sessions;
    private final TaskService tasks;
    private final PresenceService presence;

    public FocusSessionRecorder(SessionService sessions, TaskService tasks, PresenceService presence) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.tasks = Objects.requireNonNull(tasks, "tasks");
        this.presence = Objects.requireNonNull(presence, "presence");
    }

    @Override
    public void focusCompleted(String roomCode, TimerState.FinishedFocus focus) {
        Objects.requireNonNull(focus, "focus");
        int completedTasks = (int) tasks.listTasks(roomCode).stream()
                .filter(Task::completed)
                .filter(task -> within(task.updatedAt(), focus.startedAt(), focus.endedAt()))
                .count();
        int participants = presence.snapshot(roomCode).participants().size();
        sessions.recordCompleted(roomCode, focus.startedAt(), focus.endedAt(),
                focus.focusSeconds(), completedTasks, participants);
    }

    private static boolean within(Instant at, Instant from, Instant to) {
        return !at.isBefore(from) && !at.isAfter(to);
    }
}
