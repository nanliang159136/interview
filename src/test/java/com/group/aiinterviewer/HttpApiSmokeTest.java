package com.group.aiinterviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.service.AudioTranscoder;
import com.group.aiinterviewer.service.LlmService;
import com.group.aiinterviewer.service.asr.AsrProvider;
import com.group.aiinterviewer.service.asr.QwenAsrProvider;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * HTTP 层冒烟测试：七个接口（含 T-A-07 的 {@code POST /api/asr}）+ 错误处理 + 幂等
 * —— <b>真正发 HTTP 请求，但模型是假的</b>。
 *
 * <p>解决的问题：前面的单测都在测 service 内部（{@code decide}、{@code normalizeReport}），
 * 但"接口到底还通不通"是另一类问题：字段名拼错、注解漏了、异常没被全局处理器接住、
 * 序列化多出一个键 …… 这些只有走一遍 HTTP 才会暴露。</p>
 *
 * <p><b>为什么用 {@code @MockBean LlmService}</b>：任务卡要求"把 llm.chat 换掉，不真实调模型"。
 * 好处有三：① 测试<b>离线可跑</b>（{@code mvn -o test} 不联网）；② 不花钱；
 * ③ 可以精确控制模型输出，比如故意返回"抱歉我无法完成"，用来验证降级路径不崩。</p>
 *
 * <p><b>会话为什么每次新建</b>：{@code @DirtiesContext} 会重启整个 Spring 容器（慢十几秒），
 * 而本应用所有会话状态都在 {@code sessions/{id}.json} 里，互不干扰。
 * 所以每个用例自己 {@code POST /api/session} 拿一个新 id 就够了。</p>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        // 会话文件写到 target/ 下：gitignore 已忽略 target/，跑完不会污染仓库
        properties = {"app.sessions-dir=./target/smoke-sessions"})
@AutoConfigureMockMvc
class HttpApiSmokeTest {

    /** 追问判断的假模型输出：永远"不追问，看下一题"，让流程稳定往下走。 */
    private static final String DECISION_JSON =
            "{\"next\":\"next_question\",\"feedback\":\"收到，我们看下一题。\",\"follow_up\":\"\","
                    + "\"reason\":\"回答已覆盖要点，继续下一题\"}";

    /** 评分报告的假模型输出：合法的四维分数 + 五个字段齐全。 */
    private static final String REPORT_JSON = "{"
            + "\"scores\":{\"correctness\":3.5,\"depth\":3.0,\"logic\":4.0,\"match\":3.0},"
            + "\"highlights\":[\"你提到了 CAS 和 synchronized 的分工\"],"
            + "\"weaknesses\":[\"扩容部分讲得比较笼统\"],"
            + "\"suggestions\":[\"补一个线上高并发场景的具体例子\"],"
            + "\"references\":[]}";

    /** 模型"抽风"时的输出：不是 JSON，用来验证降级路径（必须 200，不能 500）。 */
    private static final String BROKEN_MODEL_OUTPUT = "抱歉，我无法完成这个任务。";

    /** 一条"正常作答"的长文本：超过 10 字、不含"不知道"这类放弃关键词。 */
    private static final String GOOD_ANSWER =
            "ConcurrentHashMap 用 CAS 往空桶里插元素，桶里已有元素时用 synchronized 锁桶头节点，"
                    + "所以锁的粒度是一个桶，并发度基本等于桶的数量。";

    private static final Set<String> NEXT_VALUES = Set.of("follow_up", "next_question", "finish");

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockBean
    private LlmService llmService;

    /**
     * 每个用例都先把"假模型"调好：追问判断返回 next_question，报告返回合法 JSON。
     * 需要验证降级路径的用例会在自己方法里再覆盖一次。
     */
    @BeforeEach
    void stubLlm() {
        when(llmService.chat(anyString(), anyString(), anyDouble())).thenReturn(DECISION_JSON);
        when(llmService.chatForReport(anyString(), anyString())).thenReturn(REPORT_JSON);
        when(llmService.isReachable()).thenReturn(true);
    }

    // ==========================================================
    // 1~2：/api/ping 与 /api/positions
    // ==========================================================

    @Test
    @DisplayName("GET /api/ping → 200，msg=pong，llm_ok 是布尔，version 是字符串")
    void pingReturnsPong() throws Exception {
        JsonNode body = ok(get("/api/ping"));

        assertEquals("pong", body.get("msg").asText());
        assertTrue(body.get("llm_ok").isBoolean(), "llm_ok 必须是布尔，实际=" + body.get("llm_ok"));
        assertTrue(body.get("version").isTextual(), "version 必须是字符串");
    }

    @Test
    @DisplayName("GET /api/positions → 200，positions 是数组且长度 ≥ 2，每项含 id/name")
    void positionsReturnList() throws Exception {
        JsonNode body = ok(get("/api/positions"));

        JsonNode positions = body.get("positions");
        assertNotNull(positions, "必须返回 positions 字段（契约是 {\"positions\":[...]} 外壳）");
        assertTrue(positions.isArray(), "positions 必须是数组");
        assertTrue(positions.size() >= 2, "至少要有两个岗位，实际=" + positions.size());
        for (JsonNode position : positions) {
            assertFalse(position.get("id").asText().isBlank(), "每个岗位都必须有 id");
            assertFalse(position.get("name").asText().isBlank(), "每个岗位都必须有 name");
        }
    }

    // ==========================================================
    // 3~5：创建会话
    // ==========================================================

    @Test
    @DisplayName("POST /api/session 合法 body → 200 且有非空 session_id")
    void createSessionReturnsId() throws Exception {
        JsonNode body = ok(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"position_id\":\"java-backend\"}"));

        assertFalse(body.get("session_id").asText().isBlank(), "session_id 不能为空");
        assertEquals("java-backend", body.get("position_id").asText());
        assertEquals(8, body.get("total_questions").asInt());
    }

    @Test
    @DisplayName("POST /api/session 空 body → 400 INVALID_INPUT，且不含堆栈")
    void createSessionWithoutPositionIsRejected() throws Exception {
        assertError(post("/api/session").contentType(MediaType.APPLICATION_JSON).content("{}"),
                400, "INVALID_INPUT");
    }

    @Test
    @DisplayName("POST /api/session 非法岗位 → 400 INVALID_INPUT")
    void createSessionWithUnknownPositionIsRejected() throws Exception {
        assertError(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"position_id\":\"python\"}"), 400, "INVALID_INPUT");
    }

    // ==========================================================
    // 6~8：取题
    // ==========================================================

    @Test
    @DisplayName("GET /api/session/{id}/question → 200，七个键齐全")
    void questionHasAllContractKeys() throws Exception {
        String sessionId = createSession();
        JsonNode body = ok(get("/api/session/" + sessionId + "/question"));

        for (String key : List.of("qid", "question", "type", "round", "is_follow_up", "index", "total")) {
            assertTrue(body.has(key), "题目视图缺少字段 " + key + "，实际=" + body);
        }
        assertTrue(body.get("is_follow_up").isBoolean(), "is_follow_up 必须是布尔");
        assertEquals(8, body.get("total").asInt());
    }

    @Test
    @DisplayName("GET /api/session/{id}/question 连查两次 → 响应完全一致（刷新页面不跳题）")
    void questionIsIdempotent() throws Exception {
        String sessionId = createSession();

        String first = raw(get("/api/session/" + sessionId + "/question"));
        String second = raw(get("/api/session/" + sessionId + "/question"));

        assertEquals(first, second, "同一个会话连查两次必须一模一样");
    }

    @Test
    @DisplayName("会话结束后再查题目 → finished=true（前端据此不再渲染旧题，TC-008）")
    void questionMarksFinishedAfterSessionEnds() throws Exception {
        String sessionId = createSession();
        JsonNode before = ok(get("/api/session/" + sessionId + "/question"));
        assertFalse(before.get("finished").asBoolean(), "进行中的会话 finished 必须是 false");

        ok(post("/api/session/" + sessionId + "/finish"));

        JsonNode after = ok(get("/api/session/" + sessionId + "/question"));
        assertTrue(after.get("finished").asBoolean(), "已结束的会话必须返回 finished=true");
    }

    @Test
    @DisplayName("GET /api/session/不存在的id/question → 404 SESSION_NOT_FOUND")
    void questionOfUnknownSessionIs404() throws Exception {
        assertError(get("/api/session/nonexistent/question"), 404, "SESSION_NOT_FOUND");
    }

    // ==========================================================
    // 9~13：提交作答
    // ==========================================================

    @Test
    @DisplayName("POST /api/session/{id}/answer 合法 → 200，next 三选一，有 feedback")
    void answerReturnsDecision() throws Exception {
        String sessionId = createSession();
        String qid = currentQid(sessionId);

        JsonNode body = ok(answerRequest(sessionId, qid, GOOD_ANSWER));

        assertTrue(NEXT_VALUES.contains(body.get("next").asText()),
                "next 只能是 follow_up / next_question / finish，实际=" + body.get("next"));
        assertTrue(body.has("feedback"), "必须带 feedback");
        assertTrue(body.has("degraded"), "必须带 degraded 降级标记");
        assertFalse(body.get("degraded").asBoolean(), "模型正常时 degraded=false");
    }

    @Test
    @DisplayName("模型调用异常 → 作答仍 200 且 degraded=true（前端据此显示重试/刷新提示）")
    void answerMarksDegradedWhenModelFails() throws Exception {
        when(llmService.chat(anyString(), anyString(), anyDouble()))
                .thenThrow(new RuntimeException("模拟模型超时"));
        String sessionId = createSession();
        String qid = currentQid(sessionId);

        JsonNode body = ok(answerRequest(sessionId, qid, GOOD_ANSWER));

        assertEquals("next_question", body.get("next").asText(), "模型异常仍要降级换题");
        assertTrue(body.get("degraded").asBoolean(), "模型异常必须标记 degraded=true");
        assertFalse(body.get("feedback").asText().isBlank(), "仍要有中文点评");
    }

    @Test
    @DisplayName("POST /api/session/{id}/answer 缺 answer_text → 400 INVALID_INPUT")
    void answerWithoutTextIsRejected() throws Exception {
        String sessionId = createSession();
        String qid = currentQid(sessionId);

        assertError(post("/api/session/" + sessionId + "/answer")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"qid\":\"" + qid + "\"}"), 400, "INVALID_INPUT");
    }

    @Test
    @DisplayName("POST /api/session/{id}/answer answer_text 全空白 → 400 INVALID_INPUT")
    void answerWithBlankTextIsRejected() throws Exception {
        String sessionId = createSession();
        String qid = currentQid(sessionId);

        assertError(answerRequest(sessionId, qid, "    "), 400, "INVALID_INPUT");
    }

    @Test
    @DisplayName("POST /api/session/不存在的id/answer → 404 SESSION_NOT_FOUND")
    void answerToUnknownSessionIs404() throws Exception {
        assertError(answerRequest("nonexistent", "JB-T-001", GOOD_ANSWER), 404, "SESSION_NOT_FOUND");
    }

    @Test
    @DisplayName("答满 8 题后再提交一题 → next 必须是 finish，不能退回 next_question")
    void eighthAnswerFinishesInterview() throws Exception {
        String sessionId = createSession();

        String lastNext = "";
        for (int index = 0; index < 8; index++) {
            String qid = currentQid(sessionId);
            lastNext = ok(answerRequest(sessionId, qid, GOOD_ANSWER)).get("next").asText();
            if ("follow_up".equals(lastNext)) {
                // 假模型永远不追问，这条只是防御：真追问了就用同一道题再答一次，别让循环计数错位
                lastNext = ok(answerRequest(sessionId, qid, GOOD_ANSWER)).get("next").asText();
            }
        }
        assertEquals("finish", lastNext, "第 8 次作答必须结束面试");

        // 边界：结束之后再提交一题，仍然只能说 finish（前端据此跳报告页）
        String extraQid = currentQid(sessionId);
        JsonNode extra = ok(answerRequest(sessionId, extraQid, GOOD_ANSWER));
        assertEquals("finish", extra.get("next").asText(), "答满之后不能再退回 next_question");
    }

    // ==========================================================
    // 14~17：报告
    // ==========================================================

    @Test
    @DisplayName("未答过题就 finish → 200 + status=empty，四项分数为 null，5 个数组字段都不是 null")
    void finishWithoutAnswerIsEmptyReport() throws Exception {
        String sessionId = createSession();

        JsonNode body = ok(post("/api/session/" + sessionId + "/finish"));

        assertEquals("empty", body.get("status").asText());
        assertEquals(0, body.get("answered_count").asInt());
        assertTrue(body.get("overall").isNull(), "empty 场景 overall 必须是 null");
        for (String field : List.of("correctness", "depth", "logic", "match")) {
            assertTrue(body.get("scores").get(field).isNull(), field + " 在 empty 场景必须是 null");
        }
        for (String arrayField : List.of("highlights", "weaknesses", "suggestions", "references", "qa_history")) {
            JsonNode array = body.get(arrayField);
            assertTrue(array.isArray(), arrayField + " 必须是数组而不是 null");
        }
        // 契约要求 highlights/weaknesses/suggestions 至少一条（T-A-05 已验收的行为）：
        // 一题未答时给出的是一条"为什么评估不了"的说明，而不是空数组 —— 报告页才不会出现空白板块
        assertTrue(body.get("highlights").size() >= 1, "highlights 至少一条说明");
        assertTrue(body.get("weaknesses").size() >= 1, "weaknesses 至少一条说明");
        assertTrue(body.get("suggestions").size() >= 1, "suggestions 至少一条说明");
        // references / qa_history 没有素材，必须是真正的空数组
        assertEquals(0, body.get("references").size(), "没答过题就不该有引用");
        assertEquals(0, body.get("qa_history").size(), "没答过题 qa_history 必须为空");
    }

    @Test
    @DisplayName("答过题再 finish → 200，status ∈ {done, partial}，overall 非 null")
    void finishAfterAnswerProducesReport() throws Exception {
        String sessionId = createSession();
        String qid = currentQid(sessionId);
        ok(answerRequest(sessionId, qid, GOOD_ANSWER));

        JsonNode body = ok(post("/api/session/" + sessionId + "/finish"));

        assertTrue(Set.of("done", "partial").contains(body.get("status").asText()),
                "实际 status=" + body.get("status"));
        assertFalse(body.get("overall").isNull(), "答过题的报告 overall 不能为 null");
        assertEquals(1, body.get("answered_count").asInt());
        assertFalse(body.get("scores").get("correctness").isNull());
    }

    @Test
    @DisplayName("finish 连打两次 + GET /report 一次 → 三者逐字节相同（幂等，不重复扣费）")
    void reportIsByteIdenticalAcrossCalls() throws Exception {
        String sessionId = createSession();
        ok(answerRequest(sessionId, currentQid(sessionId), GOOD_ANSWER));

        String first = raw(post("/api/session/" + sessionId + "/finish"));
        String second = raw(post("/api/session/" + sessionId + "/finish"));
        String third = raw(get("/api/session/" + sessionId + "/report"));

        assertEquals(first, second, "两次 finish 必须逐字节相同");
        assertEquals(first, third, "GET /report 必须和 finish 的结果逐字节相同");
    }

    @Test
    @DisplayName("GET /api/session/不存在的id/report → 404 SESSION_NOT_FOUND")
    void reportOfUnknownSessionIs404() throws Exception {
        assertError(get("/api/session/nonexistent/report"), 404, "SESSION_NOT_FOUND");
    }

    // ==========================================================
    // 18~19：错误路径（HTTP 语义）
    // ==========================================================

    @Test
    @DisplayName("POST /api/ping（方法不对）→ 405 + INVALID_INPUT，不是 500")
    void wrongMethodIs405() throws Exception {
        assertError(post("/api/ping"), 405, "INVALID_INPUT");
    }

    @Test
    @DisplayName("GET 不存在的路径 → 404 + error.code，不是 500")
    void unknownPathIs404() throws Exception {
        assertError(get("/api/nonexistent"), 404, "INVALID_INPUT");
    }

    // ==========================================================
    // 20：统一错误体形状（第 4/5/8/10/11/12/17/18/19 条一起校验）
    // ==========================================================

    @Test
    @DisplayName("所有错误响应体只有 error.code / error.message 两个键，且不含任何堆栈痕迹")
    void everyErrorBodyHasContractShape() throws Exception {
        String sessionId = createSession();
        String qid = currentQid(sessionId);

        // 依次触发各种错误：没写断言的部分 = assertError 已经断言过状态码与 code
        List<MvcResult> errorResponses = new ArrayList<>();
        errorResponses.add(perform(post("/api/session").contentType(MediaType.APPLICATION_JSON).content("{}")));
        errorResponses.add(perform(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"position_id\":\"python\"}")));
        errorResponses.add(perform(get("/api/session/nonexistent/question")));
        errorResponses.add(perform(post("/api/session/" + sessionId + "/answer")
                .contentType(MediaType.APPLICATION_JSON).content("{\"qid\":\"" + qid + "\"}")));
        errorResponses.add(perform(answerRequest(sessionId, qid, "   ")));
        errorResponses.add(perform(answerRequest("nonexistent", "JB-T-001", GOOD_ANSWER)));
        errorResponses.add(perform(get("/api/session/nonexistent/report")));
        errorResponses.add(perform(post("/api/ping")));
        errorResponses.add(perform(get("/api/nonexistent")));

        for (MvcResult result : errorResponses) {
            JsonNode body = json(result);
            Set<String> topKeys = fieldNames(body);
            assertEquals(Set.of("error"), topKeys, "错误响应顶层只能有 error 一个键，实际=" + topKeys);

            JsonNode error = body.get("error");
            Set<String> errorKeys = fieldNames(error);
            assertEquals(Set.of("code", "message"), errorKeys,
                    "error 里只能有 code 和 message，实际=" + errorKeys);
            assertFalse(error.get("code").asText().isBlank(), "error.code 不能为空");

            String message = error.get("message").asText();
            for (String leak : List.of("java.", "at com.group", "Exception", "\tat", "springframework",
                    "StackTrace", "NullPointer", "Caused by")) {
                assertFalse(message.contains(leak),
                        "错误提示里绝不能出现堆栈痕迹（" + leak + "），实际=" + message);
            }
        }
    }

    // ==========================================================
    // 21：降级路径
    // ==========================================================

    @Test
    @DisplayName("模型返回非法内容 → finish 仍然 200 + 报告可用（降级不崩）")
    void brokenModelStillProducesReport() throws Exception {
        when(llmService.chatForReport(anyString(), anyString())).thenReturn(BROKEN_MODEL_OUTPUT);
        String sessionId = createSession();
        ok(answerRequest(sessionId, currentQid(sessionId), GOOD_ANSWER));

        JsonNode body = ok(post("/api/session/" + sessionId + "/finish"));

        assertTrue(Set.of("done", "partial").contains(body.get("status").asText()));
        assertFalse(body.get("overall").isNull(), "降级报告也必须算得出 overall");
        assertFalse(body.get("scores").get("correctness").isNull(), "降级要用规则分数补上");
        assertFalse(body.get("highlights").isEmpty(), "降级也要有亮点（不能空白页）");
        assertTrue(body.get("suggestions").toString().contains("快速评估"),
                "降级报告必须在建议里说明这是快速评估，实际=" + body.get("suggestions"));
    }

    // ==========================================================
    // 22~23：顺手检查里发现的两个边界
    // ==========================================================

    @Test
    @DisplayName("提交不属于当前会话的 qid → 400 INVALID_INPUT（不是 404，也不是 500）")
    void answerWithForeignQidIsBadRequest() throws Exception {
        String sessionId = createSession();
        String currentQid = currentQid(sessionId);
        // 从兜底题库里挑一道"合法存在但不是当前题"的题号：格式合法、只是不属于这个会话
        String foreignQid = List.of("JB-T-001", "JB-T-002", "JB-P-001", "JB-S-001", "JB-B-001").stream()
                .filter(candidate -> !candidate.equals(currentQid))
                .findFirst()
                .orElseThrow();

        JsonNode body = errorBody(answerRequest(sessionId, foreignQid, GOOD_ANSWER), 400);

        assertEquals("INVALID_INPUT", body.get("error").get("code").asText(),
                "题号存在但不属于本会话，属于入参问题（400），不是资源不存在（404）");
    }

    @Test
    @DisplayName("answer_text 超过 10000 字 → 400 INVALID_INPUT（防止 prompt 与日志被撑爆）")
    void overlyLongAnswerIsRejected() throws Exception {
        String sessionId = createSession();
        String longAnswer = "并发".repeat(6000);   // 12000 字，超过上限

        JsonNode body = errorBody(answerRequest(sessionId, currentQid(sessionId), longAnswer), 400);

        assertEquals("INVALID_INPUT", body.get("error").get("code").asText());
        assertTrue(body.get("error").get("message").asText().contains("10000"),
                "提示语要写清上限，实际=" + body.get("error").get("message").asText());
    }

    // ==========================================================
    // 24~28：语音识别 POST /api/asr（T-A-07）
    //
    // 这一段的口径：语音是"可选增强"，文字作答才是主路径。
    // 所以这里的重点不是"能识别出字"（那要等 Key），而是
    // "任何一条坏路径都不会变成 500，提示语都能指导用户改用文字"。
    // ==========================================================

    @Test
    @DisplayName("POST /api/asr 没带 audio 字段 → 400 INVALID_INPUT（不是 500）")
    void asrWithoutFileIsBadRequest() throws Exception {
        assertError(multipartPost("/api/asr"), 400, "INVALID_INPUT");
    }

    @Test
    @DisplayName("POST /api/asr 传了空文件 → 400 INVALID_INPUT")
    void asrWithEmptyFileIsBadRequest() throws Exception {
        MockMultipartFile empty = new MockMultipartFile("audio", "empty.webm",
                "audio/webm", new byte[0]);

        assertError(multipartPost("/api/asr").file(empty), 400, "INVALID_INPUT");
    }

    @Test
    @DisplayName("POST /api/asr 超过 10MB → 400 INVALID_INPUT，提示语写明上限")
    void asrWithTooLargeFileIsBadRequest() throws Exception {
        // 11MB 假数据：不追求是合法音频，这条只验"大小闸门在转码之前"
        byte[] tooLarge = new byte[11 * 1024 * 1024];
        MockMultipartFile file = new MockMultipartFile("audio", "big.webm",
                "audio/webm", tooLarge);

        JsonNode body = errorBody(multipartPost("/api/asr").file(file), 400);

        assertEquals("INVALID_INPUT", body.get("error").get("code").asText());
        assertTrue(body.get("error").get("message").asText().contains("10MB"),
                "要告诉用户上限是多少，实际=" + body.get("error").get("message").asText());
    }

    @Test
    @DisplayName("POST /api/asr 没配 Key（默认环境）→ 503 ASR_UNAVAILABLE + 契约原文 message")
    void asrWithoutKeyIs503WithContractMessage() throws Exception {
        MockMultipartFile file = new MockMultipartFile("audio", "a.webm",
                "audio/webm", "fake-webm-bytes".getBytes(StandardCharsets.UTF_8));

        JsonNode body = errorBody(multipartPost("/api/asr").file(file), 503);

        assertEquals("ASR_UNAVAILABLE", body.get("error").get("code").asText());
        // 这句话是契约钉死的，前端按它弹提示 —— 必须逐字相同，一个字都不能改
        assertEquals("语音识别服务未配置，请使用文字作答", body.get("error").get("message").asText(),
                "契约原文，不许改字，实际=" + body.get("error").get("message").asText());
    }

    @Test
    @DisplayName("GET /api/asr（方法不对）→ 405 INVALID_INPUT，不是 500")
    void getAsrIs405() throws Exception {
        assertError(get("/api/asr"), 405, "INVALID_INPUT");
    }

    /**
     * 降级路径：<b>配了 Key，但这台机器上没有 ffmpeg</b>。
     *
     * <p>这是最容易被写成 500 的一条：为了验证它，必须让 {@code AudioTranscoder}
     * 真的处于"找不到 ffmpeg"的状态（候选列表为空），而不是靠 mock 假装 ——
     * 所以这里用 {@code @TestConfiguration} 换掉那个 Bean，其余全是真实代码。</p>
     *
     * <p>为什么单独开一个 Spring 上下文：{@code asr.api-key} 必须是"有值"的，
     * 否则请求会停在"未配置"那一步，根本走不到转码。</p>
     */
    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "app.sessions-dir=./target/smoke-sessions",
                    "asr.api-key=test-key-for-smoke-test"})
    @AutoConfigureMockMvc
    class AsrWithoutFfmpeg {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @Test
        @DisplayName("配了 Key 但 ffmpeg 不可用 + 上传 webm → 503 转码工具不可用（不是 500）")
        void webmWithoutFfmpegIs503() throws Exception {
            MockMultipartFile file = new MockMultipartFile("audio", "a.webm",
                    "audio/webm", "fake-webm-bytes".getBytes(StandardCharsets.UTF_8));

            MvcResult result = mockMvc.perform(multipartPost("/api/asr").file(file)).andReturn();
            String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

            assertEquals(503, result.getResponse().getStatus(),
                    "ffmpeg 缺失属于「服务暂时不可用」，不是我们的 bug（500），实际 body=" + raw);
            JsonNode body = objectMapper.readTree(raw);
            assertEquals("ASR_UNAVAILABLE", body.get("error").get("code").asText());
            assertEquals("语音转码工具不可用，请使用文字作答", body.get("error").get("message").asText(),
                    "这条提示语和「未配置」要分开，运维才知道该去装 ffmpeg 而不是配 Key");
        }

        /**
         * 把真实的 {@code AudioTranscoder} 换成一个"候选列表为空"的实例。
         *
         * @return 永远解析不到 ffmpeg 的转码器
         */
        @TestConfiguration
        static class NoFfmpegAvailable {

            @Bean
            @Primary
            AudioTranscoder noFfmpegTranscoder() {
                // 候选列表为空 + 不探测 PATH：这才是"这台机器上没有 ffmpeg"的真实状态
                return new AudioTranscoder("", List.of());
            }
        }
    }

    /**
     * 正向路径（用假厂商）：<b>有 Key、ffmpeg 不缺、输入本来就是 16kHz WAV</b>。
     *
     * <p>这里故意上传 WAV 而不是 webm：{@code AudioTranscoder} 认出 RIFF/WAVE 头就<b>跳过转码</b>，
     * 于是这条用例不依赖本机装没装 ffmpeg，离线/换机器都能跑。
     * 同时它钉住了两件容易写错的事：① 响应体是 {@code {"text","duration_ms"}} 两个键；
     * ② {@code duration_ms} 是<b>音频时长</b>（3 秒 = 3000），不是服务端处理耗时。</p>
     */
    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "app.sessions-dir=./target/smoke-sessions",
                    "asr.api-key=test-key-for-smoke-test"})
    @AutoConfigureMockMvc
    class AsrRecognizesWav {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @MockBean
        private AsrProvider asrProvider;

        @Test
        @DisplayName("配了 Key + 上传 3 秒 WAV → 200，恰好两个键，duration_ms=3000")
        void threeSecondWavReturnsTextAndDuration() throws Exception {
            when(asrProvider.recognize(any())).thenReturn("这是一段测试语音的识别结果");
            MockMultipartFile wav = new MockMultipartFile("audio", "a.wav",
                    "audio/wav", silentWav(3));

            MvcResult result = mockMvc.perform(multipartPost("/api/asr").file(wav)).andReturn();
            String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);

            assertEquals(200, result.getResponse().getStatus(), "期望 200，实际 body=" + raw);
            JsonNode body = objectMapper.readTree(raw);

            assertEquals(Set.of("text", "duration_ms"), fieldNames(body),
                    "响应体只能有契约约定的两个键，实际=" + fieldNames(body));
            assertEquals("这是一段测试语音的识别结果", body.get("text").asText());
            assertEquals(3000L, body.get("duration_ms").asLong(),
                    "duration_ms 是音频时长（3 秒），不是处理耗时");
            // 键顺序也要钉住：duration_ms 在 text 后面（前端按顺序渲染不受影响，但契约就是契约）
            assertEquals("text", body.fieldNames().next());
        }
    }

    /**
     * 百炼真实现（{@code QwenAsrProvider}）的五个分支：<b>不发一次真实请求</b>。
     *
     * <p>怎么做到的：{@code QwenAsrProvider} 把"发 HTTP"单拎成了 protected 的 {@code callApi}，
     * 这里用一个匿名/子类覆盖它返回假响应即可 —— 不引 mock HTTP server、不加依赖、离线可跑。
     * 走完整的 HTTP → Service → Provider → 解析 链路，所以断言的是<b>真实状态码</b>，
     * 不是"某个方法返回了某个值"。</p>
     */
    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "app.sessions-dir=./target/smoke-sessions",
                    "asr.api-key=sk-test-fake-key-for-smoke"})
    @AutoConfigureMockMvc
    class QwenAsrProviderBranches {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @Autowired
        private StubQwenAsrProvider stubProvider;

        @Test
        @DisplayName("百炼 200 但 content 是空数组（静音）→ 200 + text 为空串，不是 503")
        void qwenProviderEmptyContentReturnsEmptyText() throws Exception {
            stubProvider.respondWith(200, """
                    {"output":{"choices":[{"finish_reason":"stop",
                     "message":{"content":[],"role":"assistant"}}]},
                     "usage":{"audio_tokens":75,"seconds":3,"total_tokens":75},
                     "request_id":"81382fc5-test"}
                    """);

            JsonNode body = uploadWav(3);

            assertTrue(body.get("text").isTextual(), "text 必须是字符串，实际=" + body);
            assertEquals("", body.get("text").asText(), "没有语音时应该是空串，不是错误也不是 503");
            assertEquals(3000L, body.get("duration_ms").asLong(), "时长照常返回");
        }

        @Test
        @DisplayName("百炼 401 → 503 ASR_UNAVAILABLE，message 指向 ASR_API_KEY（不是 500）")
        void qwenProviderAuthFailureIs503() throws Exception {
            stubProvider.respondWith(401, """
                    {"code":"InvalidApiKey","message":"Invalid API-key provided.",
                     "request_id":"auth-test"}
                    """);

            JsonNode body = uploadWavExpecting(503, 2);

            assertEquals("ASR_UNAVAILABLE", body.get("error").get("code").asText());
            assertTrue(body.get("error").get("message").asText().contains("ASR_API_KEY"),
                    "鉴权失败要告诉运维去查哪个变量，实际=" + body.get("error").get("message").asText());
        }

        @Test
        @DisplayName("百炼 200 但返回 HTML（网关错误页）→ 503，不是 500")
        void qwenProviderGarbageJsonIs503() throws Exception {
            stubProvider.respondWith(200, "<html><body><h1>502 Bad Gateway</h1></body></html>");

            JsonNode body = uploadWavExpecting(503, 2);

            assertEquals("ASR_UNAVAILABLE", body.get("error").get("code").asText());
        }

        @Test
        @DisplayName("音频超过 200 秒 → 400 INVALID_INPUT（用户改一改就能过，不是服务挂了）")
        void qwenProviderOverlongAudioIs400() throws Exception {
            // 201 秒 = 201 × 32000 字节 ≈ 6.4MB，远小于 10MB 上传上限，所以能走到"时长闸门"这一层
            MockMultipartFile tooLong = new MockMultipartFile("audio", "long.wav",
                    "audio/wav", silentWav(201));

            JsonNode body = upload(tooLong, 400);

            assertEquals("INVALID_INPUT", body.get("error").get("code").asText(),
                    "音频太长是入参问题（400），不是服务不可用（503）");
            assertTrue(body.get("error").get("message").asText().contains("请分段作答"),
                    "要告诉用户怎么办，实际=" + body.get("error").get("message").asText());
        }

        @Test
        @DisplayName("百炼 200 且有文字 → 200，text 等于原文，键集合恰为 {text, duration_ms}")
        void qwenProviderReturnsRecognizedText() throws Exception {
            stubProvider.respondWith(200, """
                    {"output":{"choices":[{"finish_reason":"stop",
                     "message":{"content":[{"text":"欢迎使用阿里云。"}],"role":"assistant"}}]},
                     "usage":{"audio_tokens":75,"seconds":3,"total_tokens":75},
                     "request_id":"ok-test"}
                    """);

            JsonNode body = uploadWav(3);

            assertEquals("欢迎使用阿里云。", body.get("text").asText());
            assertEquals(Set.of("text", "duration_ms"), fieldNames(body),
                    "响应体只能有契约约定的两个键，实际=" + fieldNames(body));
            assertEquals(3000L, body.get("duration_ms").asLong());
        }

        /**
         * 上传一段 3 秒静音 WAV，断言 200 并返回 body。
         *
         * @param seconds 秒数
         * @return 响应 JSON
         */
        private JsonNode uploadWav(int seconds) throws Exception {
            return upload(new MockMultipartFile("audio", "a.wav", "audio/wav", silentWav(seconds)), 200);
        }

        /**
         * 上传一段静音 WAV，断言指定状态码并返回 body。
         *
         * @param status  期望状态码
         * @param seconds 秒数
         * @return 响应 JSON
         */
        private JsonNode uploadWavExpecting(int status, int seconds) throws Exception {
            return upload(new MockMultipartFile("audio", "a.wav", "audio/wav", silentWav(seconds)), status);
        }

        /**
         * 发一次语音上传并断言状态码。
         *
         * @param file   表单文件
         * @param status 期望状态码
         * @return 响应 JSON
         */
        private JsonNode upload(MockMultipartFile file, int status) throws Exception {
            MvcResult result = mockMvc.perform(multipartPost("/api/asr").file(file)).andReturn();
            String raw = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertEquals(status, result.getResponse().getStatus(),
                    "期望 " + status + "，实际 body=" + raw);
            return objectMapper.readTree(raw);
        }

        /**
         * 把真实的 {@code QwenAsrProvider} 换成一个"HTTP 出口可编程"的子类。
         *
         * @return 桩实现
         */
        @TestConfiguration
        static class StubQwenConfiguration {

            @Bean
            @Primary
            StubQwenAsrProvider stubQwenAsrProvider() {
                return new StubQwenAsrProvider();
            }
        }
    }

    /**
     * 桩：不发真实 HTTP，{@code callApi} 直接返回测试指定的响应。
     *
     * <p>继承的是<b>真类</b>，所以请求体构造、时长闸门、响应解析、异常翻译全是真的，
     * 只有"最后一次 socket 通信"被换掉 —— 这正是我们想隔离的东西（不该在单测里花钱调云）。</p>
     */
    static class StubQwenAsrProvider extends QwenAsrProvider {

        /** 下一次 {@code callApi} 要返回的假响应（volatile：写线程与请求线程不同）。 */
        private volatile QwenAsrProvider.ApiResponse next =
                new QwenAsrProvider.ApiResponse(200, "{}");

        StubQwenAsrProvider() {
            super("sk-test-fake-key-for-smoke", "qwen3-asr-flash", "https://stub.invalid", false);
        }

        /**
         * 设定下一次调用返回什么。
         *
         * @param status HTTP 状态码
         * @param body   响应体
         */
        void respondWith(int status, String body) {
            this.next = new QwenAsrProvider.ApiResponse(status, body);
        }

        @Override
        protected QwenAsrProvider.ApiResponse callApi(String json) {
            return next;
        }
    }

    // ==========================================================
    // 测试辅助
    // ==========================================================

    /**
     * 构造一个 multipart 请求（语音识别专用）。
     *
     * <p>返回类型必须是 {@code MockMultipartHttpServletRequestBuilder}：
     * {@code .file(...)} 只定义在这个子类上，写成父类类型会编译不过。</p>
     *
     * @param url 接口路径
     * @return 请求构造器（后续用 {@code .file(...)} 挂文件）
     */
    private static org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder
            multipartPost(String url) {
        return org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .multipart(java.net.URI.create(url));
    }

    /**
     * 造一段 16kHz / 单声道 / 16bit 的静音 WAV（不依赖 ffmpeg）。
     *
     * <p>为什么自己拼字节而不是塞个二进制文件：要能在任何机器上离线跑，
     * 且"时长必须精确等于 N 秒"这件事只有自己拼才敢断言。</p>
     *
     * @param seconds 秒数
     * @return 完整的 WAV 字节（44 字节头 + 纯 PCM 数据）
     */
    private static byte[] silentWav(int seconds) {
        int sampleRate = 16000;
        int channels = 1;
        int bytesPerSample = 2;
        int dataBytes = sampleRate * channels * bytesPerSample * seconds;
        byte[] wav = new byte[44 + dataBytes];
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(wav)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buffer.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(36 + dataBytes);
        buffer.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buffer.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(16);                          // fmt chunk 长度
        buffer.putShort((short) 1);                 // PCM
        buffer.putShort((short) channels);
        buffer.putInt(sampleRate);
        buffer.putInt(sampleRate * channels * bytesPerSample);  // 字节率
        buffer.putShort((short) (channels * bytesPerSample));   // 块对齐
        buffer.putShort((short) 16);                // 位深
        buffer.put("data".getBytes(StandardCharsets.US_ASCII));
        buffer.putInt(dataBytes);
        // 采样点全 0 = 静音，时长仍严格等于 seconds 秒
        return wav;
    }

    /**
     * 发请求并断言 200，返回 JSON body。
     *
     * @param request 请求构造器
     * @return 响应 JSON
     */
    private JsonNode ok(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        MvcResult result = perform(request);
        assertEquals(200, result.getResponse().getStatus(),
                "期望 200，实际=" + result.getResponse().getStatus()
                        + "，body=" + result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return json(result);
    }

    /**
     * 发请求并把原始文本返回（用于"逐字节相同"的断言）。
     *
     * @param request 请求构造器
     * @return 响应原文
     */
    private String raw(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        MvcResult result = perform(request);
        assertEquals(200, result.getResponse().getStatus());
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    /**
     * 发请求，不做任何断言（给"批量校验错误体形状"那个用例收集样本用）。
     *
     * @param request 请求构造器
     * @return 执行结果
     */
    private MvcResult perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mockMvc.perform(request).andReturn();
    }

    /**
     * 断言错误响应：状态码 + code + 形状。
     *
     * @param request        请求构造器
     * @param expectedStatus 期望状态码
     * @param expectedCode   期望错误码
     */
    private void assertError(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                             int expectedStatus, String expectedCode) throws Exception {
        MvcResult result = perform(request);
        assertEquals(expectedStatus, result.getResponse().getStatus(),
                "期望状态码 " + expectedStatus + "，实际=" + result.getResponse().getStatus()
                        + "，body=" + result.getResponse().getContentAsString(StandardCharsets.UTF_8));

        JsonNode body = json(result);
        assertNotNull(body.get("error"), "错误响应必须带 error 对象，实际=" + body);
        assertEquals(expectedCode, body.get("error").get("code").asText(),
                "错误码不对，body=" + body);
    }

    /**
     * 断言错误响应：状态码 + 形状，并把 error 对象返回给调用方继续断言 code。
     *
     * @param request        请求构造器
     * @param expectedStatus 期望状态码
     * @return error 节点
     */
    private JsonNode errorBody(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
            int expectedStatus) throws Exception {
        MvcResult result = perform(request);
        assertEquals(expectedStatus, result.getResponse().getStatus(),
                "期望状态码 " + expectedStatus + "，实际=" + result.getResponse().getStatus()
                        + "，body=" + result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        JsonNode body = json(result);
        assertNotNull(body.get("error"), "错误响应必须带 error 对象，实际=" + body);
        return body;
    }

    /**
     * 把响应体解析成 JSON 树。
     *
     * @param result 执行结果
     * @return JSON 树
     */
    private JsonNode json(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    /**
     * @param node JSON 节点
     * @return 该节点的全部键名
     */
    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new HashSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    /**
     * 新建一个会话，返回 session_id。
     *
     * @return session_id
     */
    private String createSession() throws Exception {
        return ok(post("/api/session").contentType(MediaType.APPLICATION_JSON)
                .content("{\"position_id\":\"java-backend\"}")).get("session_id").asText();
    }

    /**
     * 取当前题的 qid。
     *
     * @param sessionId 会话 id
     * @return qid
     */
    private String currentQid(String sessionId) throws Exception {
        return ok(get("/api/session/" + sessionId + "/question")).get("qid").asText();
    }

    /**
     * 构造一次作答请求。
     *
     * @param sessionId 会话 id
     * @param qid       题目 id
     * @param answer    作答文本
     * @return 请求构造器
     */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder answerRequest(
            String sessionId, String qid, String answer) {
        String body = "{\"qid\":\"" + qid + "\",\"answer_text\":\"" + answer + "\"}";
        return post("/api/session/" + sessionId + "/answer")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }
}
