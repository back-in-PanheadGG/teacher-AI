package com.teacherai.contract.common;

public interface ActorContextProvider {

    ActorContext currentActor();

    String currentTeacherId();

    String currentStudentId();

    boolean isStudentRole();
}
