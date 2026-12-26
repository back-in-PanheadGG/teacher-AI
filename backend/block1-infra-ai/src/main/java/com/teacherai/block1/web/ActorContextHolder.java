package com.teacherai.block1.web;

import com.teacherai.block1.system.InfraProperties;
import com.teacherai.contract.common.ActorContext;
import com.teacherai.contract.common.ActorContextProvider;
import com.teacherai.contract.common.BusinessException;
import com.teacherai.contract.common.ErrorCode;
import com.teacherai.contract.common.UserRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class ActorContextHolder implements ActorContextProvider {
    private static final ThreadLocal<ActorContext> CURRENT = new ThreadLocal<>();

    private final InfraProperties infraProperties;

    public ActorContextHolder() {
        this.infraProperties = null;
    }

    @Autowired
    public ActorContextHolder(InfraProperties infraProperties) {
        this.infraProperties = infraProperties;
    }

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
        if (infraProperties != null && infraProperties.isStrictAuthEnforced()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少已认证的用户上下文");
        }
        String teacherId = currentTeacherId();
        return new ActorContext(teacherId, UserRole.TEACHER, teacherId, null, null, null, false);
    }

    @Override
    public String currentTeacherId() {
        ActorContext actor = get();
        if (actor != null) {
            if (actor.isTeacher() && actor.teacherId() != null && !actor.teacherId().isBlank()) {
                return actor.teacherId();
            }
            if (actor.isStudent()) {
                throw new BusinessException(ErrorCode.FORBIDDEN, "当前为学生身份，无法获取教师上下文");
            }
        }
        if (infraProperties != null && infraProperties.isStrictAuthEnforced()) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED, "缺少已认证的教师上下文");
        }
        return TeacherContext.getTeacherId();
    }

    @Override
    public String currentStudentId() {
        ActorContext actor = currentActor();
        if (actor.studentId() != null && !actor.studentId().isBlank()) {
            return actor.studentId();
        }
        if (actor.isStudent() && actor.actorId() != null && !actor.actorId().isBlank()) {
            return actor.actorId();
        }
        if (infraProperties != null && infraProperties.isStrictAuthEnforced()) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "当前身份不是学生，无法获取学生上下文");
        }
        return infraProperties != null ? infraProperties.getDefaultStudentId() : "student-demo-01";
    }

    @Override
    public boolean isStudentRole() {
        return currentActor().isStudent();
    }
}
