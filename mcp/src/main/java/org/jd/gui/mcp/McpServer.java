/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp;

import org.jd.gui.mcp.headless.Decompiler;
import org.jd.gui.mcp.headless.HeadlessApi;
import org.jd.gui.mcp.headed.HeadedSession;
import org.jd.gui.mcp.tools.HeadlessTools;
import org.jd.gui.mcp.tools.HeadedTools;
import org.jd.gui.mcp.tools.Tool;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MCP server over stdio (JSON-RPC 2.0).
 *
 * <p>Launch with {@code --mode headless|headed} (default headless).</p>
 *
 * <ul>
 *   <li><b>headless</b> — no GUI, no X display. Tools drive JD-Core directly via the
 *       SPI services. Use for batch decompilation, search, and source export.</li>
 *   <li><b>headed</b> — drives the existing JD-GUI Swing window (real UI that changes
 *       as the model acts), returning screenshots. Requires an X display or Xvfb.</li>
 * </ul>
 */
public class McpServer {

    protected final String mode;
    protected final Map<String, Tool> tools = new ConcurrentHashMap<>();
    protected final Object headedLock = new Object();
    protected HeadedSession headedSession;

    public McpServer(String mode) {
        this.mode = mode;
        registerTools();
    }

    protected void registerTools() {
        // A single shared headless data layer backs both modes: in headless mode
        // it is the only data path; in headed mode the gui_list_classes /
        // gui_save_all_sources tools reuse it so the container cache persists
        // across calls (server-mode context reuse).
        Decompiler decompiler = new Decompiler(new HeadlessApi());
        if ("headed".equals(mode)) {
            // Lazy: the session is started on first tool use.
            for (Tool t : HeadedTools.create(this::ensureHeadedSession, decompiler)) {
                tools.put(t.name(), t);
            }
        } else {
            for (Tool t : HeadlessTools.create(decompiler)) {
                tools.put(t.name(), t);
            }
        }
    }

    protected HeadedSession ensureHeadedSession() {
        synchronized (headedLock) {
            if (headedSession == null) {
                headedSession = new HeadedSession();
                headedSession.start();
            }
            return headedSession;
        }
    }

    // --- JSON-RPC dispatch --- //

    @SuppressWarnings("unchecked")
    public Map<String, Object> handle(Map<String, Object> request) {
        String method = (String) request.get("method");
        Object id = request.get("id");
        Object params = request.get("params");
        Map<String, Object> paramsMap = (params instanceof Map) ? (Map<String, Object>) params : new LinkedHashMap<>();

        try {
            switch (method == null ? "" : method) {
                case "initialize":
                    return result(id, initialize());
                case "initialized":
                case "notifications/initialized":
                    return null; // notification, no response
                case "tools/list":
                    return result(id, toolsList());
                case "tools/call":
                    return result(id, toolsCall(paramsMap));
                case "ping":
                    return result(id, new LinkedHashMap<>());
                default:
                    return error(id, -32601, "Method not found: " + method);
            }
        } catch (ToolException e) {
            return error(id, e.code, e.getMessage());
        } catch (Throwable t) {
            return error(id, -32603, "Internal error: " + t);
        }
    }

    protected Map<String, Object> initialize() {
        Map<String, Object> caps = new LinkedHashMap<>();
        Map<String, Object> toolsCap = new LinkedHashMap<>();
        toolsCap.put("listChanged", false);
        caps.put("tools", toolsCap);
        Map<String, Object> serverInfo = new LinkedHashMap<>();
        serverInfo.put("name", "jd-gui-mcp");
        serverInfo.put("version", "1.6.6");
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("protocolVersion", "2024-11-05");
        res.put("capabilities", caps);
        res.put("serverInfo", serverInfo);
        return res;
    }

    protected Map<String, Object> toolsList() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Tool t : tools.values()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", t.name());
            entry.put("description", t.description());
            // inputSchema is a JSON string; parse to object so it nests correctly
            entry.put("inputSchema", Json.parse(t.inputSchema()));
            list.add(entry);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("tools", list);
        return res;
    }

    @SuppressWarnings("unchecked")
    protected Map<String, Object> toolsCall(Map<String, Object> params) throws Exception {
        String name = (String) params.get("name");
        Tool tool = tools.get(name);
        if (tool == null) {
            throw new ToolException(-32602, "Unknown tool: " + name);
        }
        Map<String, Object> args = new LinkedHashMap<>();
        Object a = params.get("arguments");
        if (a instanceof Map) {
            args.putAll((Map<String, Object>) a);
        }

        Object out;
        try {
            out = tool.execute(args);
        } catch (Exception e) {
            // Tool-level failures (bad file path, missing entry, empty query, ...) are
            // recoverable: return them as isError content so the model can see the message
            // and correct its call, rather than as a JSON-RPC protocol error it can't inspect.
            String msg = e.getMessage();
            if (msg == null || msg.isEmpty()) msg = e.toString();
            return errorContent("Tool '" + name + "' failed: " + msg);
        }

        // If the tool already returned an MCP content envelope, pass it through.
        if (out instanceof Map && ((Map<String, Object>) out).containsKey("content")) {
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("content", ((Map<String, Object>) out).get("content"));
            res.put("isError", ((Map<String, Object>) out).getOrDefault("isError", false));
            return res;
        }
        // Otherwise wrap the object as a single text content block (JSON-serialized).
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", out == null ? "null" : (out instanceof String ? (String) out : Json.stringify(out)));
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", java.util.Collections.singletonList(content));
        res.put("isError", false);
        return res;
    }

    /** Build an MCP tool result marked as an error (recoverable; the model can read the text). */
    protected Map<String, Object> errorContent(String message) {
        Map<String, Object> content = new LinkedHashMap<>();
        content.put("type", "text");
        content.put("text", message);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("content", java.util.Collections.singletonList(content));
        res.put("isError", true);
        return res;
    }

    // --- response helpers --- //

    protected Map<String, Object> result(Object id, Object result) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("jsonrpc", "2.0");
        r.put("id", id);
        r.put("result", result);
        return r;
    }

    protected Map<String, Object> error(Object id, int code, String message) {
        Map<String, Object> err = new LinkedHashMap<>();
        err.put("code", code);
        err.put("message", message);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("jsonrpc", "2.0");
        r.put("id", id);
        r.put("error", err);
        return r;
    }

    // --- main loop --- //

    public void run(BufferedReader in, Writer out) throws IOException {
        String line;
        while ((line = in.readLine()) != null) {
            if (line.trim().isEmpty()) continue;
            Map<String, Object> request;
            try {
                request = Json.parseObject(line);
            } catch (Exception e) {
                Map<String, Object> err = error(null, -32700, "Parse error: " + e.getMessage());
                write(out, err);
                continue;
            }
            Map<String, Object> response = handle(request);
            if (response != null) {
                write(out, response);
            }
        }
    }

    protected void write(Writer out, Map<String, Object> msg) throws IOException {
        out.write(Json.stringify(msg));
        out.write("\n");
        out.flush();
    }

    public static void main(String[] args) throws Exception {
        String mode = "headless";
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--mode=")) {
                mode = a.substring("--mode=".length());
            } else if (a.equals("--mode") && i + 1 < args.length) {
                mode = args[++i];
            } else if (a.equals("--headed")) {
                mode = "headed";
            } else if (a.equals("--headless")) {
                mode = "headless";
            }
        }
        if ("headed".equals(mode) && System.getenv("DISPLAY") == null) {
            System.err.println("[jd-gui-mcp] WARNING: no $DISPLAY set. Headed mode needs an X display.");
            System.err.println("[jd-gui-mcp] Run under Xvfb, e.g.:  Xvfb :99 -screen 0 1280x900x24 &  DISPLAY=:99 java -jar jd-gui-mcp.jar --mode headed");
        }
        // Capture the real stdout for protocol output, then redirect System.out to stderr
        // so any stray prints from third-party threads (e.g. the Swing L&F file-loading
        // thread) cannot corrupt the JSON-RPC stream on stdout.
        java.io.PrintStream protocolOut = System.out;
        System.setOut(System.err);

        McpServer server = new McpServer(mode);
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(protocolOut, StandardCharsets.UTF_8));
        server.run(in, out);
    }

    /** Thrown by tools to produce a clean JSON-RPC error response. */
    public static class ToolException extends RuntimeException {
        final int code;
        public ToolException(int code, String msg) { super(msg); this.code = code; }
    }
}
