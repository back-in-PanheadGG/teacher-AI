package com.teacherai.block1.service;

import com.teacherai.contract.chat.IntentSnapshotDTO;
import com.teacherai.contract.lesson.LessonCandidateDTO;
import com.teacherai.contract.lesson.LessonSnapshotDTO;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class InteractiveLessonJacksonTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void readsNestedRecordsThroughStructuredCandidateAndSnapshot() {
        var example = mapper.readTree(Path.of("../../docs/interactive-lesson-contract.json").toFile());
        var snapshot = mapper.treeToValue(example.get("snapshot"), LessonSnapshotDTO.class);
        var intent = mapper.treeToValue(example.get("intent"), IntentSnapshotDTO.class);
        var candidateJson = mapper.createObjectNode();
        candidateJson.set("title", example.get("snapshot").get("title"));
        candidateJson.set("blocks", example.get("snapshot").get("blocks"));
        var candidate = mapper.readValue(candidateJson.toString(), LessonCandidateDTO.class);

        assertEquals(snapshot.blocks(), candidate.blocks());
        assertEquals(2, candidate.blocks().getFirst().codePayload().variants().getFirst().modifiedLines().size());
        assertEquals("B", candidate.blocks().getLast().exercisePayload().correctKey());
        assertEquals("头插法", candidate.blocks().getFirst().terms().getFirst().term());
        assertEquals("PASS", snapshot.qualityGate().getFirst().status());
        assertEquals("会用 Python 类和对象", intent.priorKnowledge());
    }

    @Test
    void readsLegacyJsonWithMissingInteractiveFields() {
        var snapshot = mapper.readValue("""
                {"title":"旧版本","versionNo":1,"blocks":[
                  {"blockId":"code","blockType":"CODE","codePayload":{"language":"python","sourceCode":"x = 1"}}
                ]}
                """, LessonSnapshotDTO.class);
        var intent = mapper.readValue("""
                {"topic":"旧课题","needCodeDemo":true}
                """, IntentSnapshotDTO.class);

        assertNull(snapshot.qualityGate());
        assertNull(snapshot.blocks().getFirst().terms());
        assertNull(snapshot.blocks().getFirst().codePayload().variants());
        assertNull(intent.priorKnowledge());
    }
}
