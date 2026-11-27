package com.studyroom.session;

import com.studyroom.presence.PresenceService;
import com.studyroom.task.Task;
import com.studyroom.task.TaskService;
import com.studyroom.timer.TimerState;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;

/** A finished focus phase becomes one PostgreSQL history row with the right counts. */
class FocusSessionRecorderTest {

    private static final String ROOM = "ABC123";
    private static final Instant START = Instant.parse("2026-01-01T10:00:00Z");
    private static final Instant END = START.plusSeconds(25 * 60);

    private static Task task(boolean completed, Instant updatedAt) {
        UUID creator = UUID.randomUUID();
        return new Task(UUID.randomUUID(), ROOM, "Read chapter", completed, creator,
                START.minusSeconds(3600), updatedAt, completed ? 1 : 0);
    }

    private static PresenceService.Participant person(String name) {
        return new PresenceService.Participant(UUID.randomUUID(), name,
                PresenceService.Status.WORKING, START);
    }

    @Test
    void recordsFocusWithTasksFinishedDuringItAndCurrentParticipants() {
        SessionService sessions = mock(SessionService.class);
        TaskService tasks = mock(TaskService.class);
        PresenceService presence = mock(PresenceService.class);
        when(tasks.listTasks(ROOM)).thenReturn(List.of(
                task(true, START.plusSeconds(600)),     // done during this focus -> counts
                task(true, START.minusSeconds(60)),     // done before it -> no
                task(false, START.plusSeconds(700))));  // edited but not done -> no
        when(presence.snapshot(ROOM)).thenReturn(new PresenceService.PresenceSnapshot(
                ROOM, List.of(person("Ada"), person("Can")), END));

        new FocusSessionRecorder(sessions, tasks, presence)
                .focusCompleted(ROOM, new TimerState.FinishedFocus(START, END, 25 * 60));

        verify(sessions).recordCompleted(ROOM, START, END, 25 * 60, 1, 2);
    }
}
