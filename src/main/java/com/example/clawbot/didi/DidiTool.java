package com.example.clawbot.didi;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 滴滴出行工具 — LLM 可调用的打车/地图工具。
 *
 * <p>用户说"帮我打车去天安门"时由 DeepSeek Function Calling 触发。</p>
 * <p>参数格式严格匹配滴滴 MCP Server 定义。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "mcp.didi.enabled", havingValue = "true")
public class DidiTool {

    private final DidiMcpClient didiMcpClient;

    // ═══════════════════════════════════════════════════
    // 工具1: POI 地点搜索（参数: keywords, city）
    // ═══════════════════════════════════════════════════
    @Tool(name = "search_place", description = "搜索地点/POI信息。当需要获取某个地点的经纬度坐标时调用。返回地点名称、地址、经纬度。参数：keywords=搜索关键词，city=城市名")
    public String searchPlace(
            @ToolParam(description = "搜索关键词，如 天安门、星巴克") String keywords,
            @ToolParam(description = "城市名称，如 北京、上海") String city) {

        log.info("[行动] LLM调用工具: search_place | keywords={}, city={}", keywords, city);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("keywords", keywords);
            args.put("city", city);
            String result = didiMcpClient.executeTool("maps_textsearch", args);
            log.info("[观察] search_place 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] search_place 失败", e);
            return "搜索地点失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具2: 周边搜索（参数: keywords, location）
    // ═══════════════════════════════════════════════════
    @Tool(name = "search_around", description = "搜索周边POI。参数：keywords=搜索关键词，location=坐标(经度,纬度)，max_distance=半径(米)")
    public String searchAround(
            @ToolParam(description = "搜索关键词，如 餐厅、加油站") String keywords,
            @ToolParam(description = "位置坐标，格式：经度,纬度，如 116.397,39.908") String location,
            @ToolParam(description = "搜索半径（米），如 1000") String max_distance) {

        log.info("[行动] LLM调用工具: search_around | keywords={}, location={}", keywords, location);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("keywords", keywords);
            args.put("location", location);
            if (max_distance != null && !max_distance.isEmpty()) {
                args.put("max_distance", max_distance);
            }
            String result = didiMcpClient.executeTool("maps_place_around", args);
            log.info("[观察] search_around 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] search_around 失败", e);
            return "搜索周边失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具3: 驾车路线规划（参数: origin, destination）
    // ═══════════════════════════════════════════════════
    @Tool(name = "plan_driving_route", description = "规划驾车路线。参数：origin=起点坐标(经度,纬度)，destination=终点坐标(经度,纬度)")
    public String planDrivingRoute(
            @ToolParam(description = "起点坐标，格式：经度,纬度") String origin,
            @ToolParam(description = "终点坐标，格式：经度,纬度") String destination) {

        log.info("[行动] LLM调用工具: plan_driving_route | origin={}, destination={}", origin, destination);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("origin", origin);
            args.put("destination", destination);
            String result = didiMcpClient.executeTool("maps_direction_driving", args);
            log.info("[观察] plan_driving_route 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] plan_driving_route 失败", e);
            return "路线规划失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具4: 打车估价（参数: from_lng, from_lat, from_name, to_lng, to_lat, to_name）
    // ═══════════════════════════════════════════════════
    @Tool(name = "estimate_taxi", description = "打车估价，查看可用车型和预估价格。需要提供起终点的经纬度坐标和名称。返回各车型预估价格、预估行程时间等。")
    public String estimateTaxi(
            @ToolParam(description = "出发地经度") String from_lng,
            @ToolParam(description = "出发地纬度") String from_lat,
            @ToolParam(description = "出发地名称") String from_name,
            @ToolParam(description = "目的地经度") String to_lng,
            @ToolParam(description = "目的地纬度") String to_lat,
            @ToolParam(description = "目的地名称") String to_name) {

        log.info("[行动] LLM调用工具: estimate_taxi | from={}({},{}), to={}({},{})", from_name, from_lng, from_lat, to_name, to_lng, to_lat);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("from_lng", from_lng);
            args.put("from_lat", from_lat);
            args.put("from_name", from_name);
            args.put("to_lng", to_lng);
            args.put("to_lat", to_lat);
            args.put("to_name", to_name);
            String result = didiMcpClient.executeTool("taxi_estimate", args);
            log.info("[观察] estimate_taxi 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] estimate_taxi 失败", e);
            return "打车估价失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具5: 创建打车订单（参数: product_category, estimate_trace_id）
    // ═══════════════════════════════════════════════════
    @Tool(name = "create_taxi_order", description = "创建打车订单。必须先调用 estimate_taxi 获取 product_category 和 estimate_trace_id。这是真实下单操作！")
    public String createTaxiOrder(
            @ToolParam(description = "车型品类标识，从估价结果中获取") String product_category,
            @ToolParam(description = "预估流程ID，从估价结果中获取") String estimate_trace_id) {

        log.info("[行动] LLM调用工具: create_taxi_order | product_category={}, estimate_trace_id={}", product_category, estimate_trace_id);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("product_category", product_category);
            args.put("estimate_trace_id", estimate_trace_id);
            String result = didiMcpClient.executeTool("taxi_create_order", args);
            log.info("[观察] create_taxi_order 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] create_taxi_order 失败", e);
            return "创建打车订单失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具6: 取消打车订单（参数: order_id）
    // ═══════════════════════════════════════════════════
    @Tool(name = "cancel_taxi_order", description = "取消打车订单。参数：order_id=订单号")
    public String cancelTaxiOrder(
            @ToolParam(description = "订单号") String order_id) {

        log.info("[行动] LLM调用工具: cancel_taxi_order | order_id={}", order_id);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("order_id", order_id);
            String result = didiMcpClient.executeTool("taxi_cancel_order", args);
            log.info("[观察] cancel_taxi_order 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] cancel_taxi_order 失败", e);
            return "取消订单失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具7: 查询订单状态（参数: order_id）
    // ═══════════════════════════════════════════════════
    @Tool(name = "query_taxi_order", description = "查询打车订单状态。返回司机联系方式、车牌号、预估到达时间等。")
    public String queryTaxiOrder(
            @ToolParam(description = "订单号，不传则查询当前账号下未完成的订单") String order_id) {

        log.info("[行动] LLM调用工具: query_taxi_order | order_id={}", order_id);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            if (order_id != null && !order_id.isEmpty()) {
                args.put("order_id", order_id);
            }
            String result = didiMcpClient.executeTool("taxi_query_order", args);
            log.info("[观察] query_taxi_order 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] query_taxi_order 失败", e);
            return "查询订单失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具8: 获取司机位置（参数: order_id）
    // ═══════════════════════════════════════════════════
    @Tool(name = "get_driver_location", description = "获取司机实时位置。参数：order_id=订单号")
    public String getDriverLocation(
            @ToolParam(description = "订单号") String order_id) {

        log.info("[行动] LLM调用工具: get_driver_location | order_id={}", order_id);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("order_id", order_id);
            String result = didiMcpClient.executeTool("taxi_get_driver_location", args);
            log.info("[观察] get_driver_location 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] get_driver_location 失败", e);
            return "获取司机位置失败: " + e.getMessage();
        }
    }

    // ═══════════════════════════════════════════════════
    // 工具9: 经纬度转地址（参数: location）
    // ═══════════════════════════════════════════════════
    @Tool(name = "reverse_geocode", description = "将经纬度坐标转换为地址信息。参数：location=坐标(经度,纬度)")
    public String reverseGeocode(
            @ToolParam(description = "位置坐标，格式：经度,纬度") String location) {

        log.info("[行动] LLM调用工具: reverse_geocode | location={}", location);
        try {
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("location", location);
            String result = didiMcpClient.executeTool("maps_regeocode", args);
            log.info("[观察] reverse_geocode 返回: {} 字符", result.length());
            return result;
        } catch (Exception e) {
            log.error("[异常] reverse_geocode 失败", e);
            return "地址解析失败: " + e.getMessage();
        }
    }
}
