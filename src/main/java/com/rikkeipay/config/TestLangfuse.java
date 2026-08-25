package com.rikkeipay.config;

import com.langfuse.client.LangfuseClient;
import com.langfuse.client.resources.prompts.requests.GetPromptRequest;
import com.langfuse.client.resources.prompts.types.Prompt;
import com.langfuse.client.resources.prompts.types.TextPrompt;

public class TestLangfuse {
    public static void test(Prompt prompt) {
        prompt.visit(new Prompt.Visitor<Void>() {
            @Override
            public Void visitText(TextPrompt textPrompt) {
                System.out.println("Text prompt: " + textPrompt.getPrompt());
                return null;
            }

            @Override
            public Void visitChat(com.langfuse.client.resources.prompts.types.ChatPrompt chatPrompt) {
                System.out.println("Chat prompt");
                return null;
            }

            @Override
            public Void _visitUnknown(Object unknownType) {
                return null;
            }
        });
    }
}
