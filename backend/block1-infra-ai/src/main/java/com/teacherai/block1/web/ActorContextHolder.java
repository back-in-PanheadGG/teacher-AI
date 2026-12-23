package com.teacherai.block1.web;

import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.UserRole;
import org.springframework.stereotype.Component;

@Component
public class ActorContextHolder implements ActorContextProvider {
    private static final ThreadLocal<ActorContext> CURRENT = new ThreadLocal<>();

    public static void set(ActorContext actor) {
        CURRENT.set(actor);
    }

    public static ActorContext get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }

    @Override
    public ActorContext currentActor() {
        ActorContext actor = get();
        if (actor != null) {
            return actor;
        }
        String teacherId = currentTeacherId();
        return new ActorContext(teacherId, UserRole.TEACHER, teacherId, null, null, null, false);
    }

    @Override
    public String currentTeacherId() {
        return TeacherContext.getTeacherId();
    }

    @Override
    public String currentStudentId() {
        ActorContext actor = currentActor();
        if (actor.studentId() != null && !actor.studentId().isBlank()) {
            return actor.studentId();
        }
        return actor.isStudent() ? actor.actorId() : "student-demo-01";
    }

    @Override
    public boolean isStudentRole() {
        return currentActor().isStudent();
    }
}
