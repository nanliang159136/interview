package com.group.aiinterviewer.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.group.aiinterviewer.common.ApiException;
import com.group.aiinterviewer.model.Session;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 会话存储：内存 Map 为主，每次变更立刻落盘到 sessions/{id}.json。
 *
 * <p>解决的问题：本项目不引数据库，但面试演示时"服务重启会话就没了"是致命的
 * （评委很可能会让你重启一次）。所以内存里放一份给读得快，磁盘上再放一份防丢失。</p>
 *
 * <p><b>线程安全边界（重要，答辩必问）</b>：这里的 ConcurrentHashMap 只保证
 * "多个线程同时 put/get 不会把 Map 搞坏"，它<b>不</b>保证你拿到的 Session 对象内部
 * （ArrayList 类型的 asked / answers）被并发修改是安全的。
 * 所以凡是"读-改-写"同一会话的地方（{@code InterviewService} 里的取题、作答）
 * 都必须 {@code synchronized (session)}。本类只负责存取，不负责会话内部的并发。</p>
 */
@Service
public class SessionStore {

    private static final Logger log = LoggerFactory.getLogger(SessionStore.class);

    /** 内存里的会话表：id → 会话。 */
    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    /** 落盘目录，默认 ./sessions（已被 .gitignore 忽略，不能进 git）。 */
    private final Path sessionsDir;

    /** JSON 序列化。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造时创建目录并尝试回加载历史会话。
     *
     * @param sessionsDir 落盘目录，来自 app.sessions-dir，默认 ./sessions
     */
    public SessionStore(@Value("${app.sessions-dir:./sessions}") String sessionsDir) {
        this.sessionsDir = Path.of(sessionsDir == null || sessionsDir.isBlank() ? "./sessions" : sessionsDir.trim());
        // 打开时保留完整时间戳与中文，方便同学直接看 json 排查问题
        this.objectMapper = new ObjectMapper();
        try {
            Files.createDirectories(this.sessionsDir);
        } catch (IOException createException) {
            // 目录建不出来只影响"重启不丢会话"，不影响面试继续进行
            log.warn("会话目录创建失败 {}：{}", this.sessionsDir, createException.toString());
        }
        loadExistingSessions();
    }

    /**
     * 新建一个会话。
     *
     * @param positionId 岗位 id（调用方已校验过合法性）
     * @return 新会话（已落盘）
     */
    public Session create(String positionId) {
        Session session = new Session();
        session.setId(newSessionId());
        session.setPositionId(positionId);
        session.setCreatedAt(System.currentTimeMillis());
        sessions.put(session.getId(), session);
        save(session);
        log.info("创建会话 id={} position={}", session.getId(), positionId);
        return session;
    }

    /**
     * 按 id 查会话。
     *
     * @param sessionId 会话 id
     * @return 会话，不存在时为空
     */
    public Optional<Session> find(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(sessions.get(sessionId));
    }

    /**
     * 按 id 取会话，取不到就抛契约约定的 404。
     *
     * @param sessionId 会话 id
     * @return 会话
     * @throws ApiException 不存在时抛 SESSION_NOT_FOUND
     */
    public Session getOrThrow(String sessionId) {
        return find(sessionId).orElseThrow(() -> new ApiException(
                HttpStatus.NOT_FOUND, "SESSION_NOT_FOUND", "面试会话不存在或已过期"));
    }

    /**
     * 把会话写回磁盘（每次状态变更后都要调）。
     *
     * <p>先写 .tmp 再 rename：万一写到一半进程被关掉，也不会留下"半个 JSON"把会话读坏。
     * 落盘失败只打 warn —— 内存里的面试还能继续，不能因为磁盘问题让学生的面试中断。</p>
     *
     * @param session 会话
     */
    public void save(Session session) {
        if (session == null || session.getId() == null) {
            return;
        }
        try {
            Files.createDirectories(sessionsDir);
            String json = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(session);
            Path target = sessionsDir.resolve(session.getId() + ".json");
            Path temp = sessionsDir.resolve(session.getId() + ".json.tmp");
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException saveException) {
            log.warn("会话落盘失败 id={}：{}", session.getId(), saveException.toString());
        }
    }

    /**
     * @return 内存里的会话数量（/docs 之外排查用）
     */
    public int count() {
        return sessions.size();
    }

    /**
     * 列出「已经结束且有报告」的会话，按创建时间倒序（最新在前）。
     *
     * <p><b>为什么要过滤</b>：一场面试只有生成了报告才算"做过一次"。中途关掉页面、
     * 一题没答的会话不该出现在历史记录里 —— 它们没有分数可展示，列出来只会让列表变脏。</p>
     *
     * <p><b>为什么不读磁盘</b>：内存里的 map 就是磁盘的最新副本（每次状态变更都落盘），
     * 直接内存筛选更快，也避免与并发写入抢文件。</p>
     *
     * @param limit 最多返回多少条；小于 1 按 1 处理，防止前端传 0 或负数
     * @return 已结束会话，按 created_at 倒序
     */
    public List<Session> listFinished(int limit) {
        int safeLimit = limit < 1 ? 1 : limit;
        return sessions.values().stream()
                .filter(Session::isFinished)
                .filter(session -> session.getReport() != null)
                .sorted(Comparator.comparingLong(Session::getCreatedAt).reversed())
                .limit(safeLimit)
                .toList();
    }

    // ==========================================================
    // 内部实现
    // ==========================================================

    /**
     * 启动时扫描 sessions/*.json 回加载，服务重启后老会话还能继续用。
     *
     * <p>任何一个文件坏了都只跳过它并打 warn，绝不让启动失败。
     * （.json.tmp 这种半成品文件不会被扫到，因为只认 .json 后缀。）</p>
     */
    private void loadExistingSessions() {
        if (!Files.isDirectory(sessionsDir)) {
            return;
        }
        int loaded = 0;
        try (Stream<Path> files = Files.list(sessionsDir)) {
            for (Path file : files.toList()) {
                String fileName = file.getFileName().toString();
                if (!fileName.endsWith(".json")) {
                    continue;
                }
                try {
                    Session session = objectMapper.readValue(Files.readString(file, StandardCharsets.UTF_8), Session.class);
                    if (session.getId() == null || session.getId().isBlank()) {
                        log.warn("跳过没有 id 的会话文件：{}", fileName);
                        continue;
                    }
                    sessions.put(session.getId(), session);
                    loaded++;
                } catch (Exception parseException) {
                    log.warn("会话文件解析失败，已跳过 {}：{}", fileName, parseException.toString());
                }
            }
        } catch (IOException | UncheckedIOException listException) {
            log.warn("扫描会话目录失败 {}：{}", sessionsDir, listException.toString());
            return;
        }
        if (loaded > 0) {
            log.info("回加载历史会话 {} 个（目录：{}）", loaded, sessionsDir.toAbsolutePath().normalize());
        }
    }

    /**
     * 生成 8 位小写十六进制会话 id，例如 a1b2c3d4（契约示例就是这个形态）。
     *
     * @return 新 id
     */
    private String newSessionId() {
        String candidate;
        do {
            candidate = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        } while (sessions.containsKey(candidate));  // 极小概率撞号，撞了就重生成
        return candidate;
    }
}
