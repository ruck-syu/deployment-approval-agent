package com.deployagent.assessment;

@FunctionalInterface
public interface ToolCallListener {

    ToolCallListener NONE = (tool, arguments, result) -> {
    };

    void onToolCall(String tool, String arguments, String result);
}
