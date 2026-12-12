package com.group.aiinterviewer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.service.LlmService;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * HTTP 层冒烟测试：六个接口 + 错误处理 + 幂等 —— <b>真正发 HTTP 请求，但模型是假的</b>。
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
    // 测试辅助
    // ==========================================================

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
