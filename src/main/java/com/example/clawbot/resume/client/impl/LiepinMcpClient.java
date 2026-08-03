package com.example.clawbot.resume.client.impl;

import com.example.clawbot.resume.client.ApplicationClient;
import com.example.clawbot.resume.client.JobSearchClient;
import com.example.clawbot.resume.config.ResumePlatformConfig;
import com.example.clawbot.resume.model.ApplicationResult;
import com.example.clawbot.resume.model.JobListing;
import com.example.clawbot.resume.model.UserProfile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.*;

/**
 * 猎聘 MCP 客户端 — 通过 JSON-RPC over HTTP（Streamable HTTP）调用猎聘 MCP Agent。
 *
 * <p>猎聘 MCP 服务使用 Streamable HTTP 协议，不兼容 MCP SDK 的 SSE 传输。
 * 因此使用 RestTemplate 直接发送 JSON-RPC 请求。</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "resume.platform.provider", havingValue = "liepin")
public class LiepinMcpClient implements JobSearchClient, ApplicationClient {

    private final ResumePlatformConfig config;
    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String mcpUrl;
    private final String mcpToken;

    /** MCP 会话 ID（由服务器返回） */
    private String sessionId = null;

    public LiepinMcpClient(ResumePlatformConfig config,
                           RestTemplate restTemplate,
                           ObjectMapper objectMapper,
                           @Value("${mcp.liepin.url}") String mcpUrl,
                           @Value("${mcp.liepin.token:}") String mcpToken) {
        this.config = config;
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.mcpUrl = mcpUrl;
        this.mcpToken = mcpToken;
    }

    // ─────────────────────────────────────────────
    // JobSearchClient 接口实现
    // ─────────────────────────────────────────────

    @Override
    public List<JobListing> searchJobs(String keyword, String city, String experience, String salaryRange) {
        if (keyword == null || keyword.isBlank()) {
            log.warn("[猎聘] searchJobs 入参非法：keyword 为空");
            return Collections.emptyList();
        }

        try {
            log.info("[猎聘] 发起岗位搜索: keyword={}, city={}, experience={}, salary={}", keyword, city, experience, salaryRange);

            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("jobName", keyword);
            arguments.put("address", city != null ? city : "全国");
            if (experience != null && !experience.isBlank() && !"不限".equals(experience)) arguments.put("workExperience", experience);
            if (salaryRange != null && !salaryRange.isBlank() && !"不限".equals(salaryRange)) arguments.put("salaryFloor", salaryRange);

            JsonNode result = callMcpTool("search-jobs", arguments);
            if (result == null) {
                log.warn("[猎聘] 搜索返回空结果");
                return Collections.emptyList();
            }

            List<JobListing> jobs = parseJobList(result);
            log.info("[猎聘] 搜索完成: keyword={}, city={}, 返回 {} 个岗位", keyword, city, jobs.size());
            return jobs;

        } catch (Exception e) {
            log.error("[猎聘] 搜索异常: keyword={}, city={}, error={}", keyword, city, e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    @Override
    public JobListing getJobDetail(String jobId) {
        if (jobId == null || jobId.isBlank()) {
            log.warn("[猎聘] getJobDetail 入参非法：jobId 为空");
            return null;
        }

        try {
            log.info("[猎聘] 获取岗位详情: jobId={}", jobId);
            JsonNode result = callMcpTool("user-search-job", Map.of("jobId", jobId));
            if (result == null) return null;
            return parseJobNode(result);
        } catch (Exception e) {
            log.error("[猎聘] 岗位详情异常: jobId={}, error={}", jobId, e.getMessage(), e);
            return null;
        }
    }

    @Override
    public boolean hasApplied(String jobId, String userId) {
        log.debug("[猎聘] hasApplied 返回 false（需本地校验）: jobId={}, userId={}", jobId, userId);
        return false;
    }

    // ─────────────────────────────────────────────
    // ApplicationClient 接口实现
    // ─────────────────────────────────────────────

    @Override
    public ApplicationResult apply(JobListing job, UserProfile userProfile) {
        log.info("[猎聘] 投递岗位: {} - {}", job.getTitle(), job.getCompany());

        try {
            Map<String, Object> arguments = new LinkedHashMap<>();
            arguments.put("jobId", Long.parseLong(job.getJobId()));
            // 猎聘 MCP 只需要 jobId 和 jobKind
            String jobKind = job.getJobType() != null ? job.getJobType() : "2";
            arguments.put("jobKind", jobKind);
            log.info("[猎聘] 投递参数: jobId={}, jobKind={}", job.getJobId(), jobKind);

            JsonNode result = callMcpTool("user-apply-job", arguments);
            if (result == null) {
                return buildFailResult(job, "猎聘投递失败：MCP 返回空结果");
            }

            log.info("[猎聘] 投递响应: {}", result.toString());

            // 检查是否真的投递成功
            String dataResult = result.path("data").path("result").asText("");
            int errCode = result.path("errCode").asInt(0);

            // 判断失败条件
            boolean hasError = errCode != 0
                    || dataResult.contains("不合法")
                    || dataResult.contains("失败")
                    || dataResult.contains("错误")
                    || dataResult.contains("已投递")
                    || dataResult.contains("不能")
                    || dataResult.contains("无法");

            if (hasError) {
                log.warn("[猎聘] 投递失败: {} - {}, errCode={}, result={}", job.getTitle(), job.getCompany(), errCode, dataResult);
                return buildFailResult(job, dataResult.isEmpty() ? "投递失败(errCode=" + errCode + ")" : dataResult);
            }

            // 投递成功
            String applicationId = result.path("data").path("applicationId").asText(null);
            String message = dataResult.isEmpty() ? "投递完成" : dataResult;
            log.info("[猎聘] 投递成功: {} - {}, message={}, applicationId={}", job.getTitle(), job.getCompany(), message, applicationId);
            return ApplicationResult.builder()
                    .success(true)
                    .jobListing(job)
                    .applicationId(applicationId != null ? applicationId : "LIEPIN-" + System.currentTimeMillis())
                    .status("SUBMITTED")
                    .message(message)
                    .appliedAt(Instant.now().toString())
                    .build();

        } catch (Exception e) {
            log.error("[猎聘] 投递异常: {} - {}, error={}", job.getTitle(), job.getCompany(), e.getMessage(), e);
            return buildFailResult(job, "猎聘投递异常: " + e.getMessage());
        }
    }

    @Override
    public List<ApplicationResult> batchApply(List<JobListing> jobs, UserProfile userProfile) {
        log.info("[猎聘] 批量投递开始，共 {} 个岗位", jobs.size());
        List<ApplicationResult> results = new ArrayList<>();

        for (int i = 0; i < jobs.size(); i++) {
            JobListing job = jobs.get(i);
            try {
                results.add(apply(job, userProfile));
                if (i < jobs.size() - 1) {
                    long delayMs = config.getMinApplyInterval() * 1000L
                            + (long) (Math.random() * (config.getMaxApplyInterval() - config.getMinApplyInterval()) * 1000);
                    Thread.sleep(delayMs);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                results.add(buildFailResult(job, "投递被中断"));
            } catch (Exception e) {
                results.add(buildFailResult(job, "投递失败: " + e.getMessage()));
            }
        }

        long successCount = results.stream().filter(ApplicationResult::isSuccess).count();
        log.info("[猎聘] 批量投递完成: {}/{} 成功", successCount, jobs.size());
        return results;
    }

    @Override
    public ApplicationResult getApplicationStatus(String applicationId) {
        return ApplicationResult.builder()
                .success(true)
                .applicationId(applicationId)
                .status("SUBMITTED")
                .message("已通过猎聘投递，状态请在猎聘 APP 查看")
                .build();
    }

    // ─────────────────────────────────────────────
    // MCP JSON-RPC 调用
    // ─────────────────────────────────────────────

    /**
     * 通过 JSON-RPC over HTTP 调用 MCP 工具。
     */
    private JsonNode callMcpTool(String toolName, Map<String, Object> arguments) {
        try {
            // 第一步：如果未初始化，先发送 initialize 握手
            if (sessionId == null) {
                doInitialize();
            }

            // 第二步：发送工具调用
            String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("jsonrpc", "2.0");
            request.put("id", requestId);
            request.put("method", "tools/call");
            request.put("params", Map.of(
                    "name", toolName,
                    "arguments", arguments
            ));

            log.info("[猎聘] 调用 MCP 工具: tool={}, endpoint={}", toolName, mcpUrl);
            String responseBody = doPost(request);

            if (responseBody == null || responseBody.isBlank()) {
                log.warn("[猎聘] MCP 返回空响应");
                return null;
            }

            log.info("[猎聘] MCP 响应: {}", responseBody.length() > 500 ? responseBody.substring(0, 500) + "..." : responseBody);

            JsonNode root = objectMapper.readTree(responseBody);

            if (root.has("error")) {
                log.error("[猎聘] MCP 错误: {}", root.get("error"));
                return null;
            }

            if (root.has("result")) {
                JsonNode resultNode = root.get("result");
                // 检查 MCP 工具调用是否返回错误
                if (resultNode.has("isError") && resultNode.get("isError").asBoolean()) {
                    log.error("[猎聘] MCP 工具执行错误: {}", resultNode);
                    return null;
                }
                // 提取 content 中的文本
                return extractContent(resultNode);
            }

            return root;

        } catch (Exception e) {
            log.error("[猎聘] MCP 调用失败: tool={}, error={}", toolName, e.getMessage(), e);
            return null;
        }
    }

    /**
     * MCP 初始化握手 + 查询可用工具。
     */
    private void doInitialize() {
        log.info("[猎聘] MCP 初始化...");

        String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", "2.0");
        request.put("id", requestId);
        request.put("method", "initialize");
        request.put("params", Map.of(
                "protocolVersion", "2024-11-05",
                "capabilities", Map.of(),
                "clientInfo", Map.of(
                        "name", "clawbot",
                        "version", "1.0.0"
                )
        ));

        String response = doPost(request);
        log.info("[猎聘] MCP 初始化响应: {}", response != null && response.length() > 300 ? response.substring(0, 300) + "..." : response);

        // 发送 notifications/initialized
        Map<String, Object> notification = new LinkedHashMap<>();
        notification.put("jsonrpc", "2.0");
        notification.put("method", "notifications/initialized");
        doPost(notification);

        // 查询可用工具列表
        listTools();

        log.info("[猎聘] MCP 初始化完成");
    }

    /**
     * 查询 MCP 服务器支持的工具列表。
     */
    private void listTools() {
        try {
            String requestId = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            Map<String, Object> request = new LinkedHashMap<>();
            request.put("jsonrpc", "2.0");
            request.put("id", requestId);
            request.put("method", "tools/list");

            String response = doPost(request);
            if (response != null) {
                // 提取工具名称列表（避免打印过长的完整 JSON）
                JsonNode toolsRoot = objectMapper.readTree(response);
                JsonNode tools = toolsRoot.path("result").path("tools");
                if (tools.isArray()) {
                    List<String> names = new ArrayList<>();
                    for (JsonNode t : tools) {
                        String name = t.path("name").asText();
                        names.add(name);
                        // 打印 user-apply-job 的详细参数定义
                        if ("user-apply-job".equals(name)) {
                            log.info("[猎聘] user-apply-job 工具定义: {}", t.toString());
                        }
                    }
                    log.info("[猎聘] MCP 可用工具 ({}): {}", names.size(), names);
                }
            }
        } catch (Exception e) {
            log.warn("[猎聘] 查询工具列表失败: {}", e.getMessage());
        }
    }

    /**
     * 发送 HTTP POST 请求到 MCP 服务器。
     */
    private String doPost(Map<String, Object> body) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Accept", "application/json, text/event-stream");
            headers.set("User-Agent", "ClawBot/1.0");

            // 猎聘 MCP 认证：x-user-token（非标准 Bearer）
            if (mcpToken != null && !mcpToken.isBlank()) {
                headers.set("x-user-token", mcpToken);
            }

            // MCP Session ID
            if (sessionId != null) {
                headers.set("Mcp-Session-Id", sessionId);
            }

            String bodyJson = objectMapper.writeValueAsString(body);
            HttpEntity<String> entity = new HttpEntity<>(bodyJson, headers);

            ResponseEntity<String> response = restTemplate.exchange(mcpUrl, HttpMethod.POST, entity, String.class);

            // 提取 session ID
            String newSessionId = response.getHeaders().getFirst("Mcp-Session-Id");
            if (newSessionId != null && !newSessionId.isBlank()) {
                sessionId = newSessionId;
            }

            return response.getBody();

        } catch (Exception e) {
            log.error("[猎聘] HTTP POST 失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 从 MCP result.content 中提取文本并解析为 JSON。
     * MCP 工具返回格式: {"content":[{"type":"text","text":"...实际JSON..."}]}
     */
    private JsonNode extractContent(JsonNode resultNode) {
        JsonNode content = resultNode.path("content");
        if (content.isArray() && !content.isEmpty()) {
            for (JsonNode item : content) {
                if ("text".equals(item.path("type").asText())) {
                    String text = item.path("text").asText("");
                    if (text.isBlank()) continue;
                    try {
                        return objectMapper.readTree(text);
                    } catch (Exception e) {
                        log.debug("[猎聘] content.text 不是 JSON，返回原始文本: {}", text.substring(0, Math.min(100, text.length())));
                        return item;
                    }
                }
            }
        }
        return resultNode;
    }

    // ─────────────────────────────────────────────
    // JSON 解析
    // ─────────────────────────────────────────────

    private List<JobListing> parseJobList(JsonNode node) {
        List<JobListing> jobs = new ArrayList<>();

        JsonNode items = null;
        if (node.isArray()) {
            items = node;
        } else if (node.has("data")) {
            JsonNode data = node.path("data");
            // 猎聘返回格式: {"data":{"list":[...]}}
            if (data.has("list")) {
                items = data.path("list");
            } else if (data.isArray()) {
                items = data;
            }
        } else if (node.has("jobs")) {
            items = node.path("jobs");
        } else if (node.has("items")) {
            items = node.path("items");
        } else if (node.has("result")) {
            items = node.path("result");
        }

        if (items == null || !items.isArray()) {
            return jobs;
        }

        for (JsonNode n : items) {
            try {
                jobs.add(parseJobNode(n));
            } catch (Exception e) {
                log.warn("[猎聘] 单条岗位解析失败: {}", e.getMessage());
            }
        }
        return jobs;
    }

    private JobListing parseJobNode(JsonNode node) {
        String city = getText(node, "location", "city", "dq", "cityName", "address");
        // 去掉 "杭州-城北" 中的区域部分，只保留城市
        if (city != null && city.contains("-")) {
            city = city.substring(0, city.indexOf("-"));
        }

        return JobListing.builder()
                .jobId(String.valueOf(getText(node, "jobId", "job_id", "id")))
                .jobType(getText(node, "jobType", "job_type"))
                .title(getText(node, "jobName", "title", "job_title"))
                .company(getText(node, "company", "compName", "company_name"))
                .companySize(getText(node, "companySize", "compScale"))
                .industry(getText(node, "industry", "compIndustry"))
                .city(city)
                .district(getText(node, "district", "area"))
                .salary(getText(node, "salary", "salaryDesc"))
                .experienceRequired(getText(node, "workYears", "experience", "workExperience"))
                .educationRequired(getText(node, "education", "eduLevel"))
                .description(getText(node, "description", "jobDesc"))
                .detailUrl(getText(node, "url", "detailUrl"))
                .publishDate(getText(node, "publishDate", "createTime"))
                .applied(false)
                .build();
    }

    private String getText(JsonNode node, String... fieldNames) {
        for (String field : fieldNames) {
            JsonNode value = node.path(field);
            if (!value.isMissingNode() && !value.isNull() && !value.asText("").isEmpty()) {
                return value.asText();
            }
        }
        return null;
    }

    private ApplicationResult buildFailResult(JobListing job, String message) {
        return ApplicationResult.builder()
                .success(false)
                .jobListing(job)
                .message(message)
                .appliedAt(Instant.now().toString())
                .build();
    }
}
