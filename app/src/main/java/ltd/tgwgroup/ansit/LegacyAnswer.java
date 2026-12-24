package ltd.tgwgroup.ansit;

final class LegacyAnswer {
    static final AnswerPromptConfig PROMPT =
            new AnswerPromptConfig("角色:做题大师;任务:回答图片中的问题,要求:只回答答案");

    static AnswerPromptConfig resolvePrompt(AnswerPromptConfig custom) {
        if (custom == null || custom.text().isEmpty()) {
            return PROMPT;
        }
        return custom;
    }

    static String display(String answer) {
        String value = answer.trim();
        return value.replaceFirst("^(?:正确)?答案\\s*[:：]\\s*", "");
    }

    private LegacyAnswer() {}
}
