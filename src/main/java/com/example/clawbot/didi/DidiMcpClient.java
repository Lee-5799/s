package com.example.clawbot.didi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PostConstruct;
import java.util.*;

/**
 * 滴滴 MCP 客户端 — 通过 JSON-RPC over HTTP（Streamable HTTP）调用滴滴 MCP Server。
 *
 * <p>滴滴 MCP 使用 Streamable HTTP 协议，直接 POST JSON-RPC 请求即可，无需 SSE 长连接。</p>
 * <p>参考文档：滴滴出行 MCP 接入实现详解 v2.18</p>
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "mcp.didi.enabled", havingValue = "true")
public class DidiMcpClient {

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final String baseUrl;
    private final String apiKey;

    public DidiMcpClient(RestTemplate restTemplate,
                         ObjectMapper objectMapper,
                         @Value("${mcp.didi.base-url:https://mcp.didichuxing.com/mcp-servers}") String baseUrl,
                         @Value("${mcp.didi.api-key}") String apiKey) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
    }

    // ═══════════════════════════════════════════════════
    // 初始化
    // ═══════════════════════════════════════════════════

    @PostConstruct
    public void init() {
        log.info("[滴滴] MCP 初始化 | baseUrl={}", baseUrl);
        List<DidiToolDefinition> tools = fetchTools();
        if (tools.isEmpty()) {
            log.warn("[滴滴] 未获取到任何工具，请检查 API Key 是否正确");
        }
    }

    // ═══════════════════════════════════════════════════
    // 核心方法1: 获取工具列表
    // ═══════════════════════════════════════════════════

    /**
     * 从滴滴 MCP Server 获取可用工具列表。
     *
     * @return 工具定义列表（name, description, inputSchema）
     */
    public List<DidiToolDefinition> fetchTools() {
        log.info("[滴滴] 获取工具列表...");

        try {
            Map<String, Object> request = buildJsonRpcRequest("tools/list",
                    Map.of("_meta", Map.of("progressToken", 1)));

            String responseBody = doPost(request);
            if (responseBody == null) {
                log.warn("[滴滴] 获取工具列表失败：响应为空");
                return Collections.emptyList();
            }

            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode toolsNode = root.path("result").path("tools");

            if (!toolsNode.isArray()) {
                log.warn("[滴滴] 工具列表格式异常: {}", responseBody.substring(0, Math.min(200, responseBody.length())));
                return Collections.emptyList();
            }

            List<DidiToolDefinition> tools = new ArrayList<>();
            for (JsonNode t : toolsNode) {
                String name = t.path("name").asText();
                String description = t.path("description").asText("");
                Map<String, Object> inputSchema = objectMapper.convertValue(
                        t.path("inputSchema"), Map.class);
                tools.add(new DidiToolDefinition(name, description, inputSchema));
                // 打印每个工具的详细定义
                log.info("[滴滴] 工具: {} - {} | 参数: {}", name, description, t.path("inputSchema"));
            }

            log.info("[滴滴] 获取到 {} 个工具: {}", tools.size(),
                    tools.stream().map(DidiToolDefinition::name).toList());
            return tools;

        } catch (Exception e) {
            log.error("[滴滴] 获取工具列表异常", e);
            return Collections.emptyList();
        }
    }

    // ═══════════════════════════════════════════════════
    // 核心方法2: 执行工具调用
    // ═══════════════════════════════════════════════════

    /**
     * 调用滴滴 MCP Server 的指定工具。
     *
     * @param toolName  工具名称（如 "maps_textsearch"、"taxi_create_order"）
     * @param arguments 工具参数（JSON 对象）
     * @return 工具执行结果文本
     */
    public String executeTool(String toolName, Map<String, Object> arguments) {
        log.info("[滴滴] 执行工具: tool={}, arguments={}", toolName, arguments);

        try {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", toolName);
            params.put("arguments", arguments);
            Map<String, Object> request = buildJsonRpcRequest("tools/call", params);

            // 打印完整请求 JSON
            String requestJson = objectMapper.writeValueAsString(request);
            log.info("[滴滴] 完整请求: {}", requestJson);

            String responseBody = doPost(request);
            if (responseBody == null) {
                log.warn("[滴滴] 工具执行失败：响应为空");
                return "{\"error\": \"滴滴 MCP 响应为空\"}";
            }

            log.info("[滴滴] 工具响应: {}", responseBody);

            JsonNode root = objectMapper.readTree(responseBody);

            // 检查 JSON-RPC 级别错误
            JsonNode error = root.path("error");
            if (!error.isMissingNode()) {
                String errorMsg = error.path("message").asText("未知错误");
                log.error("[滴滴] MCP JSON-RPC 错误: {}", errorMsg);
                return "滴滴调用失败: " + errorMsg;
            }

            JsonNode resultNode = root.path("result");

            // 检查 MCP 工具级别错误（isError=true）
            if (resultNode.path("isError").asBoolean(false)) {
                JsonNode content = resultNode.path("content");
                String errorMsg = "";
                if (content.isArray() && !content.isEmpty()) {
                    errorMsg = content.get(0).path("text").asText("");
                }
                log.error("[滴滴] 工具执行错误: {}", errorMsg);
                return "滴滴工具执行失败: " + errorMsg;
            }

            // 提取 result.content[] 中的 text 内容
            JsonNode content = resultNode.path("content");
            if (content.isArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonNode item : content) {
                    if ("text".equals(item.path("type").asText())) {
                        sb.append(item.path("text").asText());
                    }
                }
                String result = sb.toString();
                log.info("[滴滴] 工具执行成功: {} 字符", result.length());
                return result;
            }

            return resultNode.toString();

        } catch (Exception e) {
            log.error("[滴滴] 工具执行异常: tool={}", toolName, e);
            return "{\"error\": \"滴滴工具执行异常: " + e.getMessage() + "\"}";
        }
    }

    // ═══════════════════════════════════════════════════
    // 便捷方法: 常用操作封装
    // ═══════════════════════════════════════════════════

    /**
     * POI 地点搜索
     */
    public String searchPlace(String keyword, String city) {
        return executeTool("maps_textsearch", Map.of("keyword", keyword, "city", city));
    }

    /**
     * 周边 POI 搜索
     */
    public String searchAround(double longitude, double latitude, int radius) {
        return executeTool("maps_place_around", Map.of(
                "longitude", longitude, "latitude", latitude, "radius", radius));
    }

    /**
     * 驾车路线规划
     */
    public String planDrivingRoute(String origin, String destination) {
        return executeTool("maps_direction_driving", Map.of(
                "origin", origin, "destination", destination));
    }

    /**
     * 打车估价
     */
    public String estimateTaxi(String startLat, String startLng, String endLat, String endLng) {
        return executeTool("taxi_estimate", Map.of(
                "startLat", startLat, "startLng", startLng,
                "endLat", endLat, "endLng", endLng));
    }

    /**
     * 创建打车订单（WRITE 操作，需确认）
     */
    public String createOrder(Map<String, Object> orderParams) {
        return executeTool("taxi_create_order", orderParams);
    }

    /**
     * 取消打车订单（WRITE 操作，需确认）
     */
    public String cancelOrder(String orderId) {
        return executeTool("taxi_cancel_order", Map.of("orderId", orderId));
    }

    /**
     * 查询订单状态
     */
    public String queryOrder(String orderId) {
        return executeTool("taxi_query_order", Map.of("orderId", orderId));
    }

    /**
     * 获取司机位置
     */
    public String getDriverLocation(String orderId) {
        return executeTool("taxi_get_driver_location", Map.of("orderId", orderId));
    }

    // ═══════════════════════════════════════════════════
    // 内部方法
    // ═══════════════════════════════════════════════════

    private Map<String, Object> buildJsonRpcRequest(String method, Map<String, Object> params) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("jsonrpc", "2.0");
        request.put("id", UUID.randomUUID().toString().replace("-", "").substring(0, 8));
        request.put("method", method);
        request.put("params", params);
        return request;
    }

    private String doPost(Map<String, Object> body) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set("Accept", "application/json");
            headers.set("User-Agent", "ClawBot/1.0");

            String url = baseUrl + "?key=" + apiKey;
            String bodyJson = objectMapper.writeValueAsString(body);
            log.debug("[滴滴] HTTP 请求: URL={}, Body={}", url, bodyJson);
            HttpEntity<String> entity = new HttpEntity<>(bodyJson, headers);

            ResponseEntity<String> response = restTemplate.exchange(url, HttpMethod.POST, entity, String.class);
            return response.getBody();

        } catch (Exception e) {
            log.error("[滴滴] HTTP POST 失败: {}", e.getMessage());
            return null;
        }
    }

    // ═══════════════════════════════════════════════════
    // 内部数据结构
    // ═══════════════════════════════════════════════════

    /**
     * 滴滴 MCP 工具定义
     */
    public record DidiToolDefinition(
            String name,
            String description,
            Map<String, Object> inputSchema
    ) {}
}
