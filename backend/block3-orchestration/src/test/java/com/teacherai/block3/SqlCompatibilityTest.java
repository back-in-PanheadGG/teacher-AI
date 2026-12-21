package com.teacherai.block3;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.UUID;

/**
 * 直接执行 docs/sql/03_chat.sql，确保工作证明（READY_TO_GENERATE）和语音转写枚举值
 * 在按脚本创建的 MySQL 兼容表结构上可写入，而不是只依赖 Hibernate 自动建表掩盖列宽。
 */
class SqlCompatibilityTest {

    @Test
    void chatDdlAcceptsReadyToGenerateAndVoiceTranscriptEnumValues() throws Exception {
        Path ddl = locateChatDdl();
        String url = "jdbc:h2:mem:chatddl" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

        try (Connection connection = DriverManager.getConnection(url, "sa", "");
             Statement statement = connection.createStatement()) {
            String scriptPath = ddl.toAbsolutePath().toString().replace('\\', '/').replace("'", "''");
            statement.execute("RUNSCRIPT FROM '" + scriptPath + "' CHARSET 'UTF-8'");
            statement.execute("""
                    INSERT INTO chat_session
                        (session_id, project_id, status, active_intent_json, created_at, updated_at)
                    VALUES
                        ('sess-ddl', 'proj-ddl', 'READY_TO_GENERATE', '{}', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                    """);
            statement.execute("""
                    INSERT INTO chat_message
                        (session_id, role, content, input_type, created_at)
                    VALUES
                        ('sess-ddl', 'USER', '语音转写文本', 'VOICE_TRANSCRIPT', CURRENT_TIMESTAMP)
                    """);

            try (var result = statement.executeQuery("""
                    SELECT s.status, m.input_type
                      FROM chat_session s
                      JOIN chat_message m ON m.session_id = s.session_id
                     WHERE s.session_id = 'sess-ddl'
                    """)) {
                org.assertj.core.api.Assertions.assertThat(result.next()).isTrue();
                org.assertj.core.api.Assertions.assertThat(result.getString("status"))
                        .isEqualTo("READY_TO_GENERATE");
                org.assertj.core.api.Assertions.assertThat(result.getString("input_type"))
                        .isEqualTo("VOICE_TRANSCRIPT");
            }
        }
    }

    private Path locateChatDdl() {
        Path current = Path.of("").toAbsolutePath().normalize();
        for (Path cursor = current; cursor != null; cursor = cursor.getParent()) {
            Path candidate = cursor.resolve("docs").resolve("sql").resolve("03_chat.sql");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("无法从 " + current + " 向上定位 docs/sql/03_chat.sql");
    }
}
