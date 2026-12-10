package com.sakezuki.backend.onboarding;

final class OnboardingDisplayName {
    private static final int ZWNJ = 0x200C;
    private static final int ZWJ = 0x200D;

    private OnboardingDisplayName() {}

    static String validate(String input) {
        String name = input == null ? "" : input.strip();
        int[] points = name.codePoints().toArray();
        if (points.length > 32 || name.codePoints().noneMatch(OnboardingDisplayName::visible)
                || input.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        for (int i = 0; i < points.length; i++) {
            int point = points[i];
            int type = Character.getType(point);
            if (type == Character.SURROGATE || point == 0x034F || point == 0x115F || point == 0x1160
                    || point == 0x3164 || point == 0xFFA0 || point == 0x2800) throw invalid();
            if (type == Character.FORMAT) {
                if ((point != ZWJ && point != ZWNJ) || i == 0 || i == points.length - 1
                        || !joins(points[i - 1]) || !joins(points[i + 1])) throw invalid();
            }
        }
        return name;
    }

    private static boolean visible(int point) {
        return switch (Character.getType(point)) {
            case Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
                 Character.MODIFIER_LETTER, Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER,
                 Character.LETTER_NUMBER, Character.OTHER_NUMBER, Character.CONNECTOR_PUNCTUATION,
                 Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                 Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                 Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL,
                 Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true;
            default -> false;
        };
    }

    private static boolean joins(int point) {
        return visible(point) || Character.getType(point) == Character.NON_SPACING_MARK
                || Character.getType(point) == Character.COMBINING_SPACING_MARK;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("표시 이름을 1~32자로 입력해 주세요.");
    }
}
