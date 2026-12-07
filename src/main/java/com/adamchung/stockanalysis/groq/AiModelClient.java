package com.adamchung.stockanalysis.groq;

/** 一次指定模型的 AI 請求；候選順序與 fallback 由 GroqClient 管理。 */
@FunctionalInterface
public interface AiModelClient {

    /** 將研究提示交給指定的模型，回傳文字與實際模型名稱。 */
    GroqClient.GeneratedSuggestion generate(String prompt, String model);
}
