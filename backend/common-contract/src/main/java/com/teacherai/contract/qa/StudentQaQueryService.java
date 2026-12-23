package com.teacherai.contract.qa;

import java.util.List;
import java.util.Optional;

public interface StudentQaQueryService {

    List<StudentQaContracts.QaTurnDTO> listTurnsByLearningSession(String studentId, String learningSessionId, int limit);

    Optional<StudentQaContracts.QaTurnDTO> findTurn(String studentId, String turnId);

    long countTurnsByKnowledgePoint(String studentId, String learningSessionId, String knowledgePoint);
}
