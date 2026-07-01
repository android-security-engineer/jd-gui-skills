/*
 * Copyright (c) 2008-2019 Emmanuel Dupuy.
 * This project is distributed under the GPLv3 license.
 * This is a Copyleft license that gives you the right to use,
 * copy and modify the code freely for non-commercial purposes.
 */

package org.jd.gui.mcp.tools;

import java.util.List;
import java.util.Map;

/**
 * A single MCP tool. Implementations register with the server and are dispatched
 * by name when the client calls {@code tools/call}.
 *
 * <p>The contract is intentionally minimal: input arrives as a map of JSON values,
 * output is any JSON-serializable object (Map/List/String/Number/Boolean).</p>
 */
public interface Tool {

    /** Tool name, e.g. {@code "decompile_file"}. */
    String name();

    /** Human-readable description shown to the model. */
    String description();

    /**
     * JSON Schema for the input arguments, serialized as a JSON string.
     * Kept as a string so we don't pull in a schema library.
     */
    String inputSchema();

    /**
     * Execute the tool.
     *
     * @param arguments parsed JSON object (may be empty)
     * @return result object; will be placed under {@code result.content} of the
     *         JSON-RPC response as a text content block when it is a String, or
     *         embedded as JSON otherwise.
     */
    Object execute(Map<String, Object> arguments) throws Exception;
}
